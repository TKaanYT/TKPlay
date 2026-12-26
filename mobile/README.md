# TKPlay for Android

The phone version of TKPlay, for Android 10 and newer. English and Turkish; it follows the phone's language.

**Install:** open the [latest release](https://github.com/TKaanYT/TKPlay/releases/latest) on your phone, download `TKPlay_X.Y.Z_android.apk`, tap it and allow installing from this source. Phones with a 32-bit system need `_android_32bit.apk`. Later versions are found and downloaded by the app itself.

It has the desktop features except the Sound Studio: search and streaming, downloads, Spotify, Deezer, Apple Music and Tidal lists, a browser with tabs and ad blocking, music finder, copyright check, subtitle reader, converter, themes and backup. It also has a 10-band equalizer and can control TKPlay on the PC.

## Build from source

You need the Android SDK (platform 36, build-tools 36.0.0) and JDK 17 or newer. Write the SDK's folder into `mobile/local.properties` as `sdk.dir=...`.

```powershell
Set-Location mobile

# Tests (the build folder must be on the same drive as the project)
.\gradlew.bat :app:testReleaseUnitTest "-PbuildRoot=D:/tkplay-mobile-test"

# APKs: %USERPROFILE%\.tkplay-target\mobile\app\outputs\apk\release
.\gradlew.bat :app:assembleRelease
```

Without a signing key of your own the APKs come out unsigned. An APK signed with another key can't be installed over the official one.

## License

The code in this folder is under the [GNU General Public License v3.0](LICENSE), because the app contains [youtubedl-android](https://github.com/yausername/youtubedl-android) and FFmpeg. It also uses [yt-dlp](https://github.com/yt-dlp/yt-dlp), AndroidX Media3, OkHttp, Coil and Bouncy Castle under their own licenses.
