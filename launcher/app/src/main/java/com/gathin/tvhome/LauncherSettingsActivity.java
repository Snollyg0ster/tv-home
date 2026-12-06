package com.gathin.tvhome;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.File;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Remote-friendly settings owned by the launcher; system settings stay one row away. */
public final class LauncherSettingsActivity extends LauncherActivity {
    private static final String LANGUAGE_CHANGED = "language_changed";
    private static final int INSTALL_PERMISSION_REQUEST = 43;
    private SharedPreferences choices;
    private final ExecutorService updateWorker = Executors.newSingleThreadExecutor();
    private TextView updateChoice;
    private boolean updateBusy;
    private File readyUpdate;
    private ReleaseUpdates.Release availableUpdate;
    private boolean languageChanged;
    private final TextView[] columnChoices = new TextView[4];
    private final TextView[] rowChoices = new TextView[4];
    private TextView wallpaperChoice;
    private TextView animationsChoice;
    private TextView advancedChoice;
    private TextView navigationHintsChoice;
    private TextView vpnChoice;
    private TextView followThemeChoice;
    private int columns;
    private int rowsBelowDock;
    private boolean animations;
    private boolean advancedEffects;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_launcher_settings);
        choices = getSharedPreferences(Config.SETTINGS_NAME, MODE_PRIVATE);
        Config config = Config.load(this);
        columns = config.columns;
        rowsBelowDock = config.rowsBelowDock;
        animations = config.animations;
        advancedEffects = config.animations && config.advancedEffects;

        TextView languageChoice = findViewById(R.id.languageChoice);
        languageChoice.setText(getString(R.string.language_state, selectedLanguage().label(this)));
        languageChoice.setOnClickListener(v -> showLanguagePicker());

        int[] ids = {R.id.columns4, R.id.columns5, R.id.columns6, R.id.columns7};
        for (int i = 0; i < ids.length; i++) {
            final int value = i + 4;
            columnChoices[i] = findViewById(ids[i]);
            columnChoices[i].setOnClickListener(v -> {
                if (columns == value) return;
                columns = value;
                choices.edit().putInt("columns", value).apply();
                setResult(RESULT_OK);
                refresh();
            });
        }
        int[] rowIds = {R.id.rows0, R.id.rows1, R.id.rows2, R.id.rows3};
        for (int i = 0; i < rowIds.length; i++) {
            final int value = i;
            rowChoices[i] = findViewById(rowIds[i]);
            rowChoices[i].setOnClickListener(v -> {
                if (rowsBelowDock == value) return;
                rowsBelowDock = value;
                choices.edit().putInt(Config.ROWS_BELOW_DOCK_KEY, value).apply();
                setResult(RESULT_OK);
                refresh();
            });
        }
        // Keep the numeric choices increasing in the Hebrew reading direction. Reorder the
        // actual views so D-pad focus follows their positions without changing the saved values.
        if (getResources().getBoolean(R.bool.rtl_app_grid)) {
            reverseRow(columnChoices);
            reverseRow(rowChoices);
        }
        wallpaperChoice = findViewById(R.id.wallpaperChoice);
        wallpaperChoice.setOnClickListener(v -> showWallpaperPicker());
        navigationHintsChoice = findViewById(R.id.navigationHintsChoice);
        navigationHintsChoice.setOnClickListener(v -> {
            boolean enabled = choices.getBoolean(Config.NAV_HINTS_KEY, true);
            choices.edit().putBoolean(Config.NAV_HINTS_KEY, !enabled).apply();
            refresh();
        });
        animationsChoice = findViewById(R.id.animationsChoice);
        animationsChoice.setOnClickListener(v -> {
            animations = !animations;
            if (!animations) advancedEffects = false;
            choices.edit().putBoolean("animations", animations)
                    .putBoolean("advanced_effects", advancedEffects).apply();
            setResult(RESULT_OK);
            refresh();
        });
        advancedChoice = findViewById(R.id.advancedChoice);
        advancedChoice.setOnClickListener(v -> {
            if (advancedEffects) {
                setAdvanced(false);
            } else {
                AlertDialog warning = new AlertDialog.Builder(this)
                        .setTitle(R.string.advanced_effects)
                        .setMessage(R.string.advanced_effects_warning)
                        .setPositiveButton(R.string.enable, (dialog, which) -> setAdvanced(true))
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
                styleDialogButton(warning, AlertDialog.BUTTON_POSITIVE);
                styleDialogButton(warning, AlertDialog.BUTTON_NEGATIVE).requestFocus();
            }
        });
        followThemeChoice = findViewById(R.id.followThemeChoice);
        followThemeChoice.setOnClickListener(v -> {
            if (!hasOnTvChoices()) return;
            choices.edit().remove("columns").remove(Config.ROWS_BELOW_DOCK_KEY).remove("animations")
                    .remove("advanced_effects").remove(Config.WALLPAPER_CHOICE_KEY).commit();
            Config current = Config.load(this);
            columns = current.columns;
            rowsBelowDock = current.rowsBelowDock;
            animations = current.animations;
            advancedEffects = current.animations && current.advancedEffects;
            setResult(RESULT_OK);
            refresh();
        });
        vpnChoice = findViewById(R.id.vpnChoice);
        refreshVpnChoice(config.vpnApp);
        vpnChoice.setOnClickListener(v -> showVpnPicker());
        findViewById(R.id.defaultHomeChoice).setOnClickListener(v -> {
            Toast.makeText(this, R.string.home_settings_help, Toast.LENGTH_LONG).show();
            open(new Intent(Settings.ACTION_HOME_SETTINGS));
        });
        findViewById(R.id.tvSettingsChoice).setOnClickListener(v ->
                open(new Intent(Settings.ACTION_SETTINGS)));
        updateChoice = findViewById(R.id.updateChoice);
        resetUpdateStatus();
        updateChoice.setOnClickListener(v -> {
            if (updateBusy) return;
            ReleaseUpdates.Release pending = ReleaseUpdates.pending(this);
            if (readyUpdate != null) installUpdate(true);
            else if (pending != null) verifyPendingUpdate(pending);
            else if (availableUpdate != null) showUpdate(availableUpdate);
            else runUpdateTask(R.string.update_checking, R.string.update_check_failed,
                        () -> ReleaseUpdates.check(this), this::onUpdateChecked);
        });
        refresh();
        languageChanged = state != null && state.getBoolean(LANGUAGE_CHANGED);
        if (languageChanged) {
            setResult(RESULT_OK);
            languageChoice.requestFocus();
        } else {
            columnChoices[Math.max(0, Math.min(columns - 4, 3))].requestFocus();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean(LANGUAGE_CHANGED, languageChanged);
    }

    private <T> void runUpdateTask(int status, int failureMessage, Callable<T> operation, Consumer<T> success) {
        if (updateBusy) return;
        updateBusy = true;
        updateChoice.setText(status);
        updateWorker.execute(() -> {
            try {
                T result = operation.call();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    resetUpdateStatus();
                    success.accept(result);
                });
            } catch (Exception failure) {
                android.util.Log.w("TvHome.Update", "Update operation failed", failure);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    resetUpdateStatus();
                    int message = failure instanceof ReleaseUpdates.InvalidApkException
                            ? R.string.update_invalid_apk : failureMessage;
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void resetUpdateStatus() {
        updateBusy = false;
        ReleaseUpdates.Release pending = ReleaseUpdates.pending(this);
        if (pending != null) {
            updateChoice.setText(getString(R.string.update_install_version, pending.label()));
        } else {
            readyUpdate = null;
            updateChoice.setText(getString(R.string.update_check_version, ReleaseUpdates.installedLabel(this)));
        }
    }

    private void onUpdateChecked(ReleaseUpdates.Release release) {
        if (release == null) {
            if (hasWindowFocus()) Toast.makeText(this, R.string.update_none, Toast.LENGTH_LONG).show();
        } else if (hasWindowFocus()) {
            showUpdate(release);
        } else {
            availableUpdate = release;
            updateChoice.setText(R.string.update_title);
        }
    }

    private void showUpdate(ReleaseUpdates.Release release) {
        availableUpdate = null;
        resetUpdateStatus();
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.update_title)
                .setMessage(getString(R.string.update_versions, ReleaseUpdates.installedLabel(this), release.label()))
                .setPositiveButton(R.string.update_download, (window, which) ->
                        runUpdateTask(R.string.update_downloading, R.string.update_download_failed,
                                () -> ReleaseUpdates.download(this, release, this::updateProgress), this::onUpdateReady))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        styleDialogButton(dialog, AlertDialog.BUTTON_POSITIVE);
        styleDialogButton(dialog, AlertDialog.BUTTON_NEGATIVE).requestFocus();
    }

    private void updateProgress(int percent) {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed() && updateBusy) {
                updateChoice.setText(getString(R.string.update_progress, percent));
            }
        });
    }

    private void verifyPendingUpdate(ReleaseUpdates.Release release) {
        runUpdateTask(R.string.update_verifying, R.string.update_invalid_apk, () -> {
            try {
                return ReleaseUpdates.verifyPending(this, release);
            } catch (Exception failure) {
                ReleaseUpdates.discardPending(this);
                throw failure;
            }
        }, apk -> {
            onUpdateReady(apk);
            if (hasWindowFocus()) installUpdate(true);
        });
    }

    private void onUpdateReady(File apk) {
        readyUpdate = apk;
        resetUpdateStatus();
    }

    private void installUpdate(boolean askForPermission) {
        if (readyUpdate == null) return;
        try {
            if (askForPermission && !getPackageManager().canRequestPackageInstalls()) {
                Intent permission = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package", getPackageName(), null));
                try {
                    startActivityForResult(permission, INSTALL_PERMISSION_REQUEST);
                    return;
                } catch (ActivityNotFoundException unavailable) {
                    // Some TV firmware exposes this step only through its installer.
                }
            }
            Uri apk = FileProvider.getUriForFile(this, getPackageName() + ".updates", readyUpdate);
            startActivity(new Intent(Intent.ACTION_INSTALL_PACKAGE, apk)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (ActivityNotFoundException | SecurityException unable) {
            Toast.makeText(this, R.string.update_failed, Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != INSTALL_PERMISSION_REQUEST) return;
        if (getPackageManager().canRequestPackageInstalls()) installUpdate(false);
        else Toast.makeText(this, R.string.update_permission_needed, Toast.LENGTH_LONG).show();
    }

    @Override protected void onDestroy() {
        updateWorker.shutdownNow();
        super.onDestroy();
    }

    private void refreshVpnChoice(String packageName) {
        String label = VpnApps.isLaunchable(getPackageManager(), packageName)
                ? VpnApps.label(getPackageManager(), packageName) : getString(R.string.vpn_choice_wifi);
        vpnChoice.setText(getString(R.string.vpn_choice_state, label));
    }

    private void showVpnPicker() {
        List<VpnApps.App> apps = VpnApps.list(getPackageManager());
        CharSequence[] labels = new CharSequence[apps.size() + 2];
        labels[0] = getString(R.string.vpn_choice_config);
        labels[1] = getString(R.string.vpn_choice_wifi);
        String current = choices.getString(Config.VPN_APP_KEY, null);
        int checked = current == null ? 0 : current.isEmpty() ? 1 : -1;
        for (int i = 0; i < apps.size(); i++) {
            VpnApps.App app = apps.get(i);
            labels[i + 2] = app.label();
            if (app.packageName().equals(current)) checked = i + 2;
        }
        AlertDialog picker = new AlertDialog.Builder(this)
                .setTitle(R.string.vpn_choice_title)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    dialog.dismiss();
                    SharedPreferences.Editor edit = choices.edit();
                    if (which == 0) edit.remove(Config.VPN_APP_KEY);
                    else edit.putString(Config.VPN_APP_KEY, which == 1 ? "" : apps.get(which - 2).packageName());
                    edit.apply();
                    refreshVpnChoice(Config.load(this).vpnApp);
                    setResult(RESULT_OK);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        styleDialogButton(picker, AlertDialog.BUTTON_NEGATIVE);
        ListView list = picker.getListView();
        list.setSelector(R.drawable.settings_choice_bg);
        list.setFocusableInTouchMode(true);
        list.requestFocusFromTouch();
        list.setSelection(Math.max(0, checked));
    }

    private void showLanguagePicker() {
        Language[] languages = Language.values();
        CharSequence[] labels = new CharSequence[languages.length];
        for (int i = 0; i < languages.length; i++) labels[i] = languages[i].label(this);
        int checked = selectedLanguage().ordinal();
        AlertDialog picker = new AlertDialog.Builder(this)
                .setTitle(R.string.language_label)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    dialog.dismiss();
                    if (which == checked) return;
                    choices.edit().putString(Language.KEY, languages[which].tag).apply();
                    languageChanged = true;
                    recreate();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        styleDialogButton(picker, AlertDialog.BUTTON_NEGATIVE);
        ListView list = picker.getListView();
        list.setSelector(R.drawable.settings_choice_bg);
        list.setFocusableInTouchMode(true);
        list.requestFocusFromTouch();
        list.setSelection(checked);
    }

    private void reverseRow(TextView[] views) {
        LinearLayout row = (LinearLayout) views[0].getParent();
        row.removeAllViews();
        for (int i = views.length - 1; i >= 0; i--) row.addView(views[i]);
    }

    private void showWallpaperPicker() {
        File dir = Config.dir(this);
        List<File> images = new java.util.ArrayList<>(WallpaperRotation.images(
                dir == null ? null : new File(dir, "wallpapers")));
        // A theme with a single wallpaper.jpg offers that picture too (Config maps the choice back to it).
        File single = dir == null ? null : new File(dir, Config.WALLPAPER_NAME);
        if (single != null && single.isFile()) images.add(0, single);
        String[] labels = new String[images.size() + 2];
        labels[0] = getString(R.string.wallpaper_theme_default);
        labels[1] = getString(R.string.wallpaper_none);
        for (int i = 0; i < images.size(); i++) labels[i + 2] = images.get(i).getName();
        String current = choices.getString(Config.WALLPAPER_CHOICE_KEY, null);
        int imageIndex = indexOf(images, current);
        int checked = "none".equals(current) ? 1 : imageIndex >= 0 ? imageIndex + 2 : 0;
        AlertDialog picker = new AlertDialog.Builder(this)
                .setTitle(R.string.wallpaper_label)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    dialog.dismiss();
                    if (which == 0) {
                        choices.edit().remove(Config.WALLPAPER_CHOICE_KEY).apply();
                    } else if (which == 1) {
                        choices.edit().putString(Config.WALLPAPER_CHOICE_KEY, "none").apply();
                    } else {
                        choices.edit().putString(Config.WALLPAPER_CHOICE_KEY,
                                images.get(which - 2).getName()).apply();
                    }
                    setResult(RESULT_OK);
                    Toast.makeText(this, R.string.wallpaper_applied, Toast.LENGTH_SHORT).show();
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        ListView list = picker.getListView();
        styleDialogButton(picker, AlertDialog.BUTTON_NEGATIVE);
        list.setSelector(R.drawable.settings_choice_bg);
        list.setFocusableInTouchMode(true);
        list.requestFocusFromTouch();
        list.setSelection(checked);
    }

    private TextView styleDialogButton(AlertDialog dialog, int button) {
        TextView view = dialog.getButton(button);
        view.setBackgroundResource(R.drawable.settings_choice_bg);
        view.setTextColor(getColor(android.R.color.white));
        return view;
    }

    private static int indexOf(List<File> images, String name) {
        if (name == null) return -1;
        for (int i = 0; i < images.size(); i++) {
            if (images.get(i).getName().equals(name)) return i;
        }
        return -1;
    }

    private void setAdvanced(boolean enabled) {
        advancedEffects = enabled;
        choices.edit().putBoolean("advanced_effects", enabled).apply();
        setResult(RESULT_OK);
        refresh();
    }

    private void refresh() {
        navigationHintsChoice.setText(getString(R.string.navigation_hints_state,
                getString(choices.getBoolean(Config.NAV_HINTS_KEY, true) ? R.string.on : R.string.off)));
        for (int i = 0; i < columnChoices.length; i++) {
            columnChoices[i].setSelected(columns == i + 4);
        }
        for (int i = 0; i < rowChoices.length; i++) {
            rowChoices[i].setSelected(rowsBelowDock == i);
        }
        animationsChoice.setText(getString(R.string.animations_state,
                getString(animations ? R.string.on : R.string.off)));
        advancedChoice.setText(getString(R.string.advanced_effects_state,
                getString(advancedEffects ? R.string.on : R.string.off)));
        advancedChoice.setEnabled(animations);
        advancedChoice.setAlpha(animations ? 1f : 0.5f);
        String wallpaperCurrent = choices.getString(Config.WALLPAPER_CHOICE_KEY, null);
        wallpaperChoice.setText(getString(R.string.wallpaper_state,
                "none".equals(wallpaperCurrent) ? getString(R.string.wallpaper_none)
                        : wallpaperCurrent != null ? wallpaperCurrent
                        : getString(R.string.wallpaper_theme_default)));
        followThemeChoice.setSelected(!hasOnTvChoices());
    }

    private boolean hasOnTvChoices() {
        return choices.contains("columns") || choices.contains(Config.ROWS_BELOW_DOCK_KEY)
                || choices.contains("animations") || choices.contains("advanced_effects")
                || choices.contains(Config.WALLPAPER_CHOICE_KEY);
    }

    private void open(Intent intent) {
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, R.string.not_available, Toast.LENGTH_LONG).show();
        }
    }
}
