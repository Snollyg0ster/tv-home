# TV Home

A lightweight home screen for Android TV 8.0 and newer. Browse all launchable apps in one grid, move favorites with the remote, and see what to watch from apps that share TV listings.

![TV Home app grid](docs/screenshots/home.png)

## Features

- **One app grid.** Newly installed launchable apps appear automatically. Hold OK on a tile to move it. The top row is your favorites.
- **Featured videos and Watch Next.** The top shelf uses artwork shared by the selected app. Watch Next shows eligible items shared through Android TV. Both depend on what installed apps publish.
- **Remote-friendly settings.** Adjust the grid, animations, and navigation hints. Choose English, Simplified Chinese, Traditional Chinese, Russian, or your TV's language. English is the default.
- **Inputs and VPN.** Switch TV inputs from Home. Assign the network button to your preferred VPN app if you use one.

![Launcher settings and language picker](docs/screenshots/language.png)

[View settings in Simplified Chinese](docs/screenshots/settings-zh-cn.png)

## Install

1. [Download the APK from Releases](https://github.com/Snollyg0ster/tv-home/releases/latest) and install it on your TV. If your firmware supports APK installation from a file manager, you can open it directly there. You can also install it with [ADB](https://developer.android.com/tools/adb).
2. Open **Home** once. In Android TV settings, choose it as the default Home app if your firmware offers that choice.
3. For the language picker, select the gear on Home, then **Launcher settings → Language**.

```sh
adb devices
adb -s SERIAL install -r downloads/android-tv-home.apk
adb -s SERIAL shell am start -n com.gathin.tvhome/.MainActivity
```

Replace `SERIAL` with the device shown by `adb devices`. If your TV supports selecting Home over ADB, run `adb -s SERIAL shell cmd package set-home-activity --user 0 com.gathin.tvhome/.MainActivity`. Firmware controls whether third-party Home activities can become the default.

APK updates require the same signing certificate as the installed copy. Uninstalling clears launcher preferences, including favorite order.

## Update on the TV

Open **Launcher settings → Check for updates**. Select **Download** if a new version is available. You can leave settings once the download finishes and return to **Install update** later. Confirm installation in Android’s installer. Your favorites and preferences carry over when updating a compatible installation. Your TV may ask you to allow TV Home to install apps the first time.

APK updates require the same signing certificate. Earlier APK copies signed with a different certificate cannot upgrade directly to this release. If an earlier launcher rejects a downloaded APK on Android 10, install the current APK over it once, then use Launcher settings for subsequent updates.

## Performance

Historical on-device comparison against the stock **Android TV Home** (`com.google.android.tvlauncher`) on the same Android TV 10 television. Cold start is the median of five `am start -W` runs. The scroll figures are medians across three runs of the same four down-and-up navigation cycles, reported by `dumpsys gfxinfo`.

| Metric | TV Home | Stock Android TV Home |
| --- | ---: | ---: |
| Cold launch to first displayed frame | 453 ms | 1,304 ms |
| Scroll frame time, p95 | 11 ms | 13 ms |
| Janky frames during scrolling | 0.00% | 1.64% |

These measurements are from earlier builds on one device. Firmware, installed apps, and the set of visible rows can change the results. First displayed frame measures rendering rather than when a tile first responds to the remote.

## Choose a VPN app

Open **Launcher settings → VPN app** to choose an installed VPN app or have the network button open Wi-Fi settings. Select **Use configuration file** to use an existing `vpn_app` setting.

Use `config.json` in the launcher's external files directory. Merge the setting below into your existing file and restart TV Home. Replace the example package with the package of your VPN app.

```json
{
  "vpn_app": "com.example.vpn"
}
```

The path on the TV is `/sdcard/Android/data/com.gathin.tvhome/files/config.json`. With no VPN app configured, the network button opens Wi-Fi settings.

## Build from source

Install JDK 17 and Android SDK Platform 34. Set `ANDROID_HOME` or configure the SDK in `launcher/local.properties`. Run the following commands from the repository root.

```sh
cd launcher
./gradlew testReleaseUnitTest assembleRelease
```

On Windows use `gradlew.bat`. The output is `launcher/app/build/outputs/apk/release/app-release.apk`.

Release assets used by the updater follow `tv-home-<versionCode>-<signing certificate SHA-256>.apk`. Increase the Android version code for each release and sign it with the existing release key.

Based on [cleanyourtv](https://github.com/Gathin23/cleanyourtv). Licensed under the [MIT License](LICENSE).
