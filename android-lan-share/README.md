# PC Monitor LAN Share for Android

Standalone Android app for browsing/downloading files from the paired Windows PC Monitor and temporarily sharing a user-selected Android folder to Windows.

- Android 11+ (minSdk 30), API 36 build.
- Select a folder using the Android system folder picker.
- Phone sharing requires an explicit confirmation and a 5-minute, 10-minute, or unlimited duration.
- Read-only file browsing and downloads; no remote write/delete operations.
- Pairing uses the 6-digit code displayed on the device being shared.
- TCP 8767 for Android sharing, UDP 8766 for discovery.

Build with JDK 17, Gradle 8.11.1, Android SDK 36:

```bash
gradle -p android-lan-share :app:assembleDebug
```

## V1.0.2 persistent device browser

- The main page keeps the local share controls (selected folder, available storage, access code, and start/stop).
- The lower area is a two-pane browser: LAN devices on the left and the selected remote device's files on the right.
- The old local "共享目录文件" listing is removed.
- Automatically discovers active Windows PC Monitor and Android LAN Share peers on UDP 8766.
- Pair once per peer. The app saves each peer's session token and reuses it when switching pages or devices.
- Use "断开" to revoke the peer token on the remote device and remove the locally saved pairing. If either side stops sharing, the old token is invalidated and pairing is required again.
- Supports Windows TCP 8765 and Android TCP 8767 with the corresponding pair/list/download endpoints.