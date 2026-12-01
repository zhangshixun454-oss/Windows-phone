# PC Monitor V2.2.0 + LAN Share

PC Monitor combines Windows hardware monitoring with a cross-platform LAN file browser for Windows and Android. Android builds retain the supplied V2.1.4 source baseline and its sensor bindings, with subsequent temperature, media playback, and file-sharing fixes. The Windows 10/11 and Windows 7 editions are built as separate projects.

## Build outputs

- `PCMonitor-Standard-V2.2.0.apk` — Android standard monitor edition.
- `PCMonitor-ZFlip5-Cover-V2.2.0.apk` — Android Z Flip5 cover-screen edition; retains four swipe pages (hardware monitor, clock/weather, dynamic wallpaper, LAN Share).
- `PCMonitor-LAN-Share-V1.1.0.apk` — standalone Android file-sharing app.
- `PCMonitor-Windows10-11-V1.2.0.exe` — .NET 10 self-contained x64 Windows 10/11 edition.
- `PCMonitor-Windows7-SP1-V1.1.0.exe` — separate .NET 6 self-contained x64 Windows 7 SP1 compatibility edition.

## LAN discovery and pairing

- Windows starts its LAN API and UDP discovery listener when PC Monitor starts.
- Android sharing is opt-in. The user chooses a folder, chooses 5 minutes, 10 minutes, or unlimited, and confirms before the foreground sharing service starts.
- Windows and Android discover both Windows and Android sharing devices on the same local network.
- A six-digit code is required for first pairing. Device tokens are persisted locally so switching pages or restarting an app does not normally require pairing again. Explicit disconnect/revocation removes the token.
- Windows PC Monitor: TCP 8765, UDP discovery 8766.
- Android LAN Share server: TCP 8767, UDP discovery 8766.
- Windows 10/11 and Windows 7 are separate builds; the older compatibility build uses the HWiNFO shared-memory adapter.

## File browser and operations

Both platforms provide a light, Explorer-style file browser with a device tree, folder navigation, search, refresh, sorting, and file details.

Supported operations on a paired remote share:
- Browse and download files.
- Create folders, cut, copy, paste, rename, and delete when the remote device has enabled write access.
- Import local files to the currently browsed remote folder.
- Windows Explorer drag-and-drop import to the current remote folder.
- Select a file with one click and use the Download command. Double-clicking a folder opens it; double-clicking a file does not start a download.

The local download folder can be configured once in Settings on each device. Later downloads use that folder by default. A running download displays only transferred bytes / total bytes and current speed. The Stop button cancels the download and removes its incomplete local file.

## Share permissions

Each device controls write access to its own shared root:
- **Read-only is the default.** Remote paired devices can browse and download only.
- **Allow changes** enables remote folder creation, upload, copy/move, rename, and delete.
- The server enforces the permission; hiding client buttons is not treated as access control.
- Access is restricted to the user-selected share root. Windows rejects path traversal and reparse points; Android uses Storage Access Framework document URIs rooted at the selected tree.

Use only on a trusted private LAN. Pairing tokens are credentials; do not share them. The Windows firewall helper limits TCP 8765 and UDP 8766 rules to the local subnet and Private profile.

## Android background persistence

The clock/weather background and dynamic wallpaper are stored independently. The app persists the selected media URI and read permission. If a provider cannot grant persistent access, the selected media is copied to app-private storage as a fallback. On restart, the app restores the previous image/video source; if the original source is no longer readable, it displays a reselect prompt rather than silently replacing the background.

Android page switching remains swipe-based and now uses short horizontal fade/slide transitions. Hardware polling is paused off the hardware-monitor page to avoid disturbing video playback.

## Build requirements

Android: JDK 17, Gradle 8.11.1, Android SDK 36, Android Gradle Plugin 8.10.1.

Windows 10/11: .NET 10 SDK.

Windows 7 compatibility build: .NET 6 SDK and the Windows 7 SP1 servicing prerequisites. Windows 7 and .NET 6 are out of support; this build is for compatibility only and is not a security-maintained platform.

## GitHub Actions

- `.github/workflows/build-android.yml` builds the standard, cover-screen, and standalone APKs, then packages the source archive.
- `.github/workflows/build-windows.yml` builds the separate Windows 10/11 and Windows 7 executables.

CI compilation verifies buildability; it does not replace end-to-end testing on the actual Windows and Android devices and Wi-Fi network.
