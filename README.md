# Xtream Expiry Manager (XEM) — Android TV source (v1.1.1)

## Included in this build
- Native Android TV / landscape remote-first interface
- Add, edit, delete and manage multiple Xtream accounts
- AES-GCM encrypted local credential storage using Android Keystore
- Check one account or all accounts against `player_api.php`
- Expiry date, days remaining, account status and connection counts
- Automatic background check every 24 hours using WorkManager, when network is available
- Optional expiry notifications at 30, 14, 7, 1 and 0 days
- Settings screen to enable/disable automatic checks and notifications
- Better handling for HTTP errors, empty replies, invalid JSON and missing `user_info`
- HTTPS by default; plain HTTP is opt-in via Settings
- All UI text in `res/values/strings.xml` for easier localisation
- Corrupt saved data is reported instead of being silently discarded
- Optional remote input: add playlists from a phone browser on the same Wi-Fi/LAN, protected by a PIN shown on the TV
- Custom XEM logo artwork used for the launcher icon, TV header, playlist cards and the phone page

## Build on Windows / Android Studio
1. Extract the ZIP (the Gradle wrapper is included).
2. Open the `XtreamExpiryManager` folder in Android Studio.
3. Allow Gradle sync and install the Android SDK platform 35 if prompted.
4. Build > Build Bundle(s) / APK(s) > Build APK(s).
5. APK: `app/build/outputs/apk/debug/app-debug.apk`.

Command line alternative (with `ANDROID_HOME` pointing at your SDK):

```
gradlew assembleDebug
```

The project uses Android Gradle Plugin 8.7.3, Kotlin 2.0.21, compile SDK 35, target SDK 35 and WorkManager 2.9.1. The included wrapper uses Gradle 8.9.

## Compatibility notes
The provider must expose the standard Xtream Codes API endpoint and return JSON containing `user_info`. Providers may disable the endpoint, return custom JSON, omit `exp_date`, block requests, or use unusual URL formats. Such accounts will show an explanatory check error or "expiry not supplied"; the app does not guess an expiry date.

Server URLs are accepted with `http://` or `https://` in any letter case. Plain HTTP is rejected until you enable it in Settings, because it sends credentials unencrypted.

## Background check behaviour
Android controls when periodic WorkManager jobs run. "Every 24 hours" means a daily repeating job, not an exact clock time; battery optimisation and Android TV firmware may delay it. A network connection is required. Notifications require Android notification permission on Android 13+. Alert messages report the actual remaining days; the 30/14/7/1/0-day bands are used only to schedule and de-duplicate them.

## Remote input from a phone
1. On the TV, open Settings and tick **Enable remote input from a phone**.
2. The main screen shows an address such as `http://192.168.1.50:8088`, a six-digit PIN, and a QR code (generated on the device, no external service).
3. On a phone connected to the same Wi-Fi/LAN, either scan the QR code — which opens the form with the PIN already filled — or open the address in a browser.
4. Enter the PIN plus the playlist name, server URL, username and password, then tap **ADD TO TV**.
5. The new playlist appears on the TV immediately and is saved with the others.

The server listens on port 8088 only while the setting is enabled. Anyone on the same LAN who knows the PIN can add playlists, so keep the PIN private. If the port is already in use, the app shows a warning. No account data leaves the local network; it goes directly from the phone to the TV.

## Release signing
A release keystore is included at `app/keystore/xem-release.jks` and is configured in `app/build.gradle.kts`. Passwords are read from `keystore.properties` in the project root. Keep both files private and back up the keystore — updates to an installed release must be signed with the same key.

Build the signed release with:

```
gradlew assembleRelease
```

Output: `app/build/outputs/apk/release/app-release.apk`.

## Security
Credentials are encrypted at rest with an Android Keystore AES key and are sent directly to the provider. HTTPS is strongly recommended and is the default. Plain HTTP must be explicitly enabled in Settings and exposes credentials in transit on the network. If stored data cannot be decrypted or parsed, the app warns you and leaves the stored payload untouched; adding a new playlist will replace it. No account details are sent to a third-party service.
