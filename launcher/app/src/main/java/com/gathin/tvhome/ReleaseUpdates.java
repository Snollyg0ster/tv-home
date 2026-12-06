package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Retrieves compatible APKs from the project's public release assets. Call off the UI thread. */
final class ReleaseUpdates {
    private static final String REPOSITORY = "Snollyg0ster/tv-home";
    private static final String API = "https://api.github.com/repos/" + REPOSITORY;
    private static final String DOWNLOAD = "https://github.com/" + REPOSITORY + "/releases/download/";
    private static final int MAX_RESPONSE = 512 * 1024;
    private static final long MAX_APK = 16 * 1024 * 1024;
    private static final Pattern APK_NAME = Pattern.compile("tv-home-([1-9][0-9]{0,8})-([a-f0-9]{64})\\.apk");
    private static final Pattern DIGEST = Pattern.compile("sha256:[a-f0-9]{64}");

    record Release(long version, String label, String url, long size, String digest) { }

    private static final String UPDATE_PREFS = "release_updates";

    private ReleaseUpdates() { }

    static String installedLabel(Context context) {
        try {
            return installed(context).versionName;
        } catch (PackageManager.NameNotFoundException impossible) {
            return "";
        }
    }

    static Release pending(Context context) {
        SharedPreferences prefs = preferences(context);
        long version = prefs.getLong("version", 0);
        String label = prefs.getString("label", "");
        String digest = prefs.getString("digest", "");
        long size = prefs.getLong("size", 0);
        File file = apkFile(context);
        try {
            if (version > version(installed(context)) && size > 0 && file.length() == size
                    && DIGEST.matcher("sha256:" + digest).matches()) {
                return new Release(version, label, "", size, digest);
            }
        } catch (PackageManager.NameNotFoundException impossible) {
            return null;
        }
        return null;
    }

    static File verifyPending(Context context, Release release) throws Exception {
        File file = apkFile(context);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new java.io.FileInputStream(file)) {
            if (copy(input, null, release.size(), digest, null) != release.size()) throw new IOException("Incomplete APK");
        }
        verify(context, release, file, digest);
        return file;
    }

    static void discardPending(Context context) {
        preferences(context).edit().clear().apply();
        apkFile(context).delete();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE);
    }

    private static File apkFile(Context context) {
        return new File(new File(context.getCacheDir(), "updates"), "tv-home-update.apk");
    }

    static Release check(Context context) throws Exception {
        PackageInfo installed = installed(context);
        String signer = signer(installed);
        if (signer == null) throw new IOException("Unable to identify signing certificate");
        HttpURLConnection connection = connect(API + "/releases/latest", "application/vnd.github+json");
        try {
            int status = connection.getResponseCode();
            if (status == HttpURLConnection.HTTP_NOT_FOUND) return null;
            if (status != HttpURLConnection.HTTP_OK) throw new IOException("Release lookup failed: " + status);
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            try (InputStream input = connection.getInputStream()) {
                copy(input, data, MAX_RESPONSE, null, null);
            }
            JSONObject release = new JSONObject(new String(data.toByteArray(), StandardCharsets.UTF_8));
            String tag = release.getString("tag_name");
            if (!tag.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")) throw new IOException("Invalid release tag");
            JSONArray assets = release.getJSONArray("assets");
            Release newest = null;
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.getJSONObject(i);
                String filename = asset.optString("name");
                Matcher name = APK_NAME.matcher(filename);
                if (!name.matches() || !signer.equals(name.group(2))) continue;
                long version = Long.parseLong(name.group(1));
                if (version <= version(installed) || newest != null && version <= newest.version()) continue;
                long size = asset.optLong("size");
                String digest = asset.optString("digest");
                if (size > 0 && size <= MAX_APK && DIGEST.matcher(digest).matches()
                        && "uploaded".equals(asset.optString("state"))) {
                    newest = new Release(version, tag, DOWNLOAD + tag + "/" + filename,
                            size, digest.substring("sha256:".length()));
                }
            }
            return newest;
        } finally {
            connection.disconnect();
        }
    }

    static File download(Context context, Release release, IntConsumer progress) throws Exception {
        File apk = apkFile(context);
        File directory = apk.getParentFile();
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Unable to create update directory");
        File partial = File.createTempFile("update-", ".apk", context.getCacheDir());
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            HttpURLConnection connection = connect(release.url(), "application/octet-stream");
            try {
                if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) throw new IOException("Download failed");
                try (InputStream input = connection.getInputStream(); OutputStream output = new FileOutputStream(partial)) {
                    if (copy(input, output, release.size(), digest, progress) != release.size()) throw new IOException("Incomplete APK");
                }
            } finally {
                connection.disconnect();
            }
            verify(context, release, partial, digest);
            android.system.Os.rename(partial.getPath(), apk.getPath());
            preferences(context).edit().putLong("version", release.version()).putString("label", release.label())
                    .putString("digest", release.digest()).putLong("size", release.size()).apply();
            return apk;
        } finally {
            partial.delete();
        }
    }

    private static void verify(Context context, Release release, File apk, MessageDigest digest) throws Exception {
        if (!release.digest().equals(hex(digest.digest()))) throw new InvalidApkException();
        PackageInfo installed = installed(context);
        // Android 10 only collects archive certificates when GET_SIGNATURES is also requested.
        int archiveFlags = signingFlags() | PackageManager.GET_SIGNATURES;
        PackageInfo candidate = context.getPackageManager().getPackageArchiveInfo(apk.getPath(), archiveFlags);
        String expectedSigner = signer(installed);
        if (candidate == null || !installed.packageName.equals(candidate.packageName)
                || version(candidate) != release.version() || version(candidate) <= version(installed)
                || expectedSigner == null || !expectedSigner.equals(signer(candidate))) {
            throw new InvalidApkException();
        }
    }

    static final class InvalidApkException extends IOException { }

    private static HttpURLConnection connect(String address, String accept) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(8_000);
        connection.setReadTimeout(8_000);
        connection.setRequestProperty("Accept", accept);
        connection.setRequestProperty("User-Agent", "TV-Home");
        return connection;
    }

    private static long copy(InputStream input, OutputStream output, long limit, MessageDigest digest,
                             IntConsumer progress)
            throws IOException {
        long copied = 0;
        byte[] buffer = new byte[8192];
        int length;
        int progressStep = -1;
        while ((length = input.read(buffer)) != -1) {
            copied += length;
            if (Thread.currentThread().isInterrupted() || copied > limit) {
                throw new IOException("Release download interrupted or too large");
            }
            if (output != null) output.write(buffer, 0, length);
            if (digest != null) digest.update(buffer, 0, length);
            int step = (int) (copied * 20 / limit);
            if (progress != null && step > progressStep) {
                progressStep = step;
                progress.accept(step * 5);
            }
        }
        return copied;
    }

    private static PackageInfo installed(Context context) throws PackageManager.NameNotFoundException {
        return context.getPackageManager().getPackageInfo(context.getPackageName(), signingFlags());
    }

    private static int signingFlags() {
        return Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
    }

    private static long version(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private static String signer(PackageInfo info) throws Exception {
        Signature[] signatures = Build.VERSION.SDK_INT >= 28
                ? (info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners()) : info.signatures;
        return signatures == null || signatures.length != 1 ? null
                : hex(MessageDigest.getInstance("SHA-256").digest(signatures[0].toByteArray()));
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            text.append(Character.forDigit((value & 0xf0) >>> 4, 16));
            text.append(Character.forDigit(value & 0x0f, 16));
        }
        return text.toString();
    }
}
