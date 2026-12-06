package com.gathin.tvhome;

import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.util.LruCache;
import android.media.tv.TvContract;
import android.media.tv.TvContract.Channels;
import android.media.tv.TvContract.PreviewPrograms;
import android.media.tv.TvContract.WatchNextPrograms;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Reads the TV provider's visible Watch Next entries using the standard TV listings permission. */
final class WatchNext {
    private static final int MAX_IMAGE_BYTES = 2 * 1024 * 1024;
    private static final int COVER_CACHE_BYTES = 8 * 1024 * 1024;
    private static final long RETRY_DELAY_MS = 60_000L;
    private static final LruCache<String, Bitmap> COVERS = new LruCache<String, Bitmap>(COVER_CACHE_BYTES) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getAllocationByteCount(); }
    };
    private static final LruCache<String, Long> FAILURES = new LruCache<>(32);
    static final String PERMISSION = "android.permission.READ_TV_LISTINGS";

    static final class Entry {
        final String owner;
        final String title;
        final Intent intent;
        final long lastEngagement;
        final String thumbnail;
        final String poster;
        Bitmap cover;
        Drawable fallbackIcon;

        Entry(String owner, String title, Intent intent, long lastEngagement, String thumbnail, String poster) {
            this.owner = owner;
            this.title = title;
            this.intent = intent;
            this.lastEngagement = lastEngagement;
            this.thumbnail = thumbnail;
            this.poster = poster;
        }
    }

    private WatchNext() { }

    static List<Entry> read(ContentResolver resolver) {
        List<Entry> result = new ArrayList<>();
        String[] columns = {"package_name", WatchNextPrograms.COLUMN_TITLE, WatchNextPrograms.COLUMN_INTENT_URI,
                WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, WatchNextPrograms.COLUMN_BROWSABLE,
                WatchNextPrograms.COLUMN_THUMBNAIL_URI, WatchNextPrograms.COLUMN_POSTER_ART_URI};
        try (Cursor rows = resolver.query(WatchNextPrograms.CONTENT_URI, columns, null, null, null)) {
            if (rows == null) return result;
            while (rows.moveToNext()) {
                String title = rows.getString(1);
                if (rows.getInt(4) == 0 || title == null || title.trim().isEmpty()) continue;
                String owner = rows.getString(0);
                Intent intent = destination(owner, rows.getString(2));
                if (intent != null) result.add(new Entry(owner, title.trim(), intent, rows.getLong(3), rows.getString(5), rows.getString(6)));
            }
        } catch (RuntimeException unavailable) {
            Log.i("TvHome.WatchNext", "TV provider did not expose Watch Next", unavailable);
        }
        result.sort(Comparator.comparingLong((Entry entry) -> entry.lastEngagement).reversed());
        return result;
    }

    private static final int MAX_PREVIEW_ATTEMPTS = 3;

    private record RankedPreview(Entry entry, int weight) { }

    /** Finds an illustrated card in the selected app's enabled preview channels. */
    static Entry readPreview(ContentResolver resolver, String owner, CancellationSignal cancellation,
                             java.util.function.BooleanSupplier stillFocused) {
        List<Long> channelIds = new ArrayList<>();
        String[] channels = {"_id", "package_name", "browsable", Channels.COLUMN_TYPE};
        String[] programs = {"package_name", PreviewPrograms.COLUMN_TITLE, PreviewPrograms.COLUMN_INTENT_URI,
                "browsable", PreviewPrograms.COLUMN_THUMBNAIL_URI, PreviewPrograms.COLUMN_POSTER_ART_URI,
                PreviewPrograms.COLUMN_WEIGHT};
        try {
            try (Cursor rows = resolver.query(Channels.CONTENT_URI, channels, null, null, null, cancellation)) {
                while (rows != null && rows.moveToNext()) {
                    cancellation.throwIfCanceled();
                    if (owner.equals(rows.getString(1)) && rows.getInt(2) != 0
                            && Channels.TYPE_PREVIEW.equals(rows.getString(3))) channelIds.add(rows.getLong(0));
                }
            }
            int attempts = 0;
            for (long channelId : channelIds) {
                List<RankedPreview> ranked = new ArrayList<>(MAX_PREVIEW_ATTEMPTS + 1);
                try (Cursor rows = resolver.query(TvContract.buildPreviewProgramsUriForChannel(channelId),
                        programs, null, null, null, cancellation)) {
                    while (rows != null && rows.moveToNext()) {
                        cancellation.throwIfCanceled();
                        if (!owner.equals(rows.getString(0)) || rows.getInt(3) == 0) continue;
                        String title = rows.getString(1);
                        int weight = rows.getInt(6);
                        String thumbnail = rows.getString(4);
                        String poster = rows.getString(5);
                        if (title == null || title.trim().isEmpty()
                                || (thumbnail == null || thumbnail.isEmpty()) && (poster == null || poster.isEmpty())) continue;
                        if (ranked.size() == MAX_PREVIEW_ATTEMPTS
                                && weight <= ranked.get(MAX_PREVIEW_ATTEMPTS - 1).weight()) continue;
                        Intent intent = destination(owner, rows.getString(2));
                        if (intent == null) continue;
                        Entry entry = new Entry(owner, title.trim(), intent, 0, thumbnail, poster);
                        ranked.add(new RankedPreview(entry, weight));
                        ranked.sort(Comparator.comparingInt(RankedPreview::weight).reversed());
                        if (ranked.size() > MAX_PREVIEW_ATTEMPTS) ranked.remove(MAX_PREVIEW_ATTEMPTS);
                    }
                }
                for (RankedPreview candidate : ranked) {
                    cancellation.throwIfCanceled();
                    Entry entry = candidate.entry();
                    entry.cover = loadCover(resolver, entry);
                    if (entry.cover != null) return entry;
                    if (++attempts == MAX_PREVIEW_ATTEMPTS) return null;
                    if (!stillFocused.getAsBoolean()) throw new java.util.concurrent.CancellationException();
                }
            }
        } catch (OperationCanceledException | java.util.concurrent.CancellationException canceled) {
            throw new java.util.concurrent.CancellationException();
        } catch (RuntimeException unavailable) {
            Log.d("TvHome.Shelf", "Preview channels unavailable", unavailable);
        }
        return null;
    }

    static Bitmap cachedCover(Entry entry) {
        Bitmap thumbnail = entry.thumbnail == null ? null : COVERS.get(entry.thumbnail);
        return thumbnail != null || entry.poster == null ? thumbnail : COVERS.get(entry.poster);
    }

    static Bitmap loadCover(ContentResolver resolver, Entry entry) {
        Bitmap image = readCover(resolver, entry.thumbnail);
        if (image == null && !java.util.Objects.equals(entry.thumbnail, entry.poster)) {
            image = readCover(resolver, entry.poster);
        }
        return image;
    }

    static void trimCovers(int level) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) COVERS.evictAll();
        else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            COVERS.trimToSize(COVER_CACHE_BYTES / 2);
    }

    private static Bitmap readCover(ContentResolver resolver, String address) {
        if (address == null || address.isEmpty() || Thread.currentThread().isInterrupted()) return null;
        Bitmap cached = COVERS.get(address);
        if (cached != null) return cached;
        Long retryAt = FAILURES.get(address);
        if (retryAt != null && android.os.SystemClock.elapsedRealtime() < retryAt) return null;
        Bitmap image = downloadCover(resolver, address);
        if (image != null) {
            COVERS.put(address, image);
            FAILURES.remove(address);
        } else if (!Thread.currentThread().isInterrupted()) {
            FAILURES.put(address, android.os.SystemClock.elapsedRealtime() + RETRY_DELAY_MS);
        }
        return image;
    }

    private static final class ImageBuffer extends ByteArrayOutputStream {
        byte[] array() { return buf; }
    }

    private static Bitmap downloadCover(ContentResolver resolver, String address) {
        try (InputStream input = openCover(resolver, Uri.parse(address))) {
            if (input == null) return null;
            ImageBuffer output = new ImageBuffer();
            byte[] buffer = new byte[8192];
            int length;
            while ((length = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted() || output.size() + length > MAX_IMAGE_BYTES) return null;
                output.write(buffer, 0, length);
            }
            byte[] bytes = output.array();
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, output.size(), options);
            if (options.outWidth <= 0 || options.outHeight <= 0) return null;
            options.inJustDecodeBounds = false;
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 640) {
                options.inSampleSize *= 2;
            }
            return BitmapFactory.decodeByteArray(bytes, 0, output.size(), options);
        } catch (IOException | RuntimeException unavailable) {
            if (unavailable instanceof InterruptedIOException && !(unavailable instanceof SocketTimeoutException)) {
                Thread.currentThread().interrupt();
                return null;
            }
            String reason = String.valueOf(unavailable.getMessage());
            java.util.regex.Matcher errno = java.util.regex.Pattern.compile("\bE[A-Z]{3,}\b").matcher(reason);
            Log.i("TvHome.WatchNext", "Cover request failed: " + unavailable.getClass().getSimpleName()
                    + (errno.find() ? " " + errno.group() : "")
                    + ": " + reason.replaceAll("[a-zA-Z]+://[^ ]+", "[URL]").replaceAll("[?&][^ ]+", "[query]"));
            return null;
        }
    }

    private static InputStream openCover(ContentResolver resolver, Uri uri) throws IOException {
        if (ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())
                || ContentResolver.SCHEME_ANDROID_RESOURCE.equals(uri.getScheme())) {
            return resolver.openInputStream(uri);
        }
        if ("http".equals(uri.getScheme())) uri = uri.buildUpon().scheme("https").build();
        if (!"https".equals(uri.getScheme())) return null;
        URLConnection connection = new URL(uri.toString()).openConnection();
        connection.setConnectTimeout(2500);
        connection.setReadTimeout(2500);
        return connection.getInputStream();
    }

    private static Intent destination(String owner, String uri) {
        if (owner == null || owner.isEmpty() || uri == null || uri.isEmpty()) return null;
        try {
            Intent intent = Intent.parseUri(uri, Intent.URI_INTENT_SCHEME);
            if (intent.getComponent() != null && !owner.equals(intent.getComponent().getPackageName())) return null;
            intent.setSelector(null);
            intent.setPackage(owner);
            intent.setFlags(0);
            intent.setClipData(null);
            return intent;
        } catch (IllegalArgumentException | URISyntaxException malformed) {
            return null;
        }
    }
}
