# PC Monitor + LAN Share

This repository combines the PC Monitor V2.1.4 Android source baseline, with V2.1.5 sensor and LAN transfer fixes plus V2.1.7 playback smoothness fixes, a standalone Android LAN Share app, and the Windows HWiNFO PC Monitor with read-only LAN file sharing.

## Build outputs (GitHub Actions)

- `PCMonitor-Standard-V2.1.7.apk` — existing standard Android build.
- `PCMonitor-ZFlip5-Cover-V2.1.7-LANShare.apk` — PC Monitor V2.1.4 with an additional LAN Share page for the Galaxy Z Flip5 cover-screen edition.
- `PCMonitor-LAN-Share-V1.0.2.apk` — standalone Android LAN Share app.
- Windows modern edition — .NET 10 self-contained x64 EXE for Windows 10/11.
- Windows 7 compatibility edition — .NET 6 self-contained x64 EXE targeting Windows 7 SP1. This uses the older HWiNFO shared-memory adapter and HWiNFO as its sensor source.

## LAN Share behavior

- Windows starts its LAN API and UDP discovery listener when PC Monitor starts. Select one folder to make it available; no folder outside that root is exposed.
- Android sharing is opt-in. The user selects a folder, chooses 5 minutes, 10 minutes, or unlimited, and confirms before the foreground sharing service starts.
- Both directions are read-only: browse folders and download files. Remote devices cannot upload, rename, modify, or delete shared files.
- Android-to-Android discovery, pairing, folder browsing, and download are supported in the Android sharing page.
- Android and Windows download clients display transferred bytes, percentage (when file size is known), and live transfer speed.
- Pairing requires the 6-digit code shown by the sharing device. Tokens are valid only for the current running share/server session.
- Windows PC Monitor: TCP 8765, UDP discovery 8766.
- Android LAN Share server: TCP 8767, UDP discovery 8766.
- The Windows firewall helper adds TCP 8765 and UDP 8766 rules limited to the local subnet and Private profile. Android uses local-network sockets; Android 16 opt-in Local Network Protection may require granting Nearby devices permission.

## Android source

`android-standard/` preserves the supplied V2.1.4 source baseline and adds the V2.1.5 CPU Package / SPD Hub temperature and LAN transfer fixes. `lan-share-core/` contains the shared transport and UI module. Its existing package IDs, sensor mappings, monitoring UI, weather/clock page, and wallpaper page are preserved. The LAN Share page is added to the cover flavor only. `lan-share-core/` is shared with the standalone app under `android-lan-share/`.

Build requirements: JDK 17, Gradle 8.11.1, Android SDK 36, Android Gradle Plugin 8.10.1.

## Windows source

`windows/PCMonitor.csproj` is the modern .NET 10 edition and retains the HWiNFO 4.0.0 adapter plus LibreHardwareMonitor fallback.

`windows/PCMonitor.Win7.csproj` is the compatibility edition targeting `net6.0-windows7.0`; it uses `Hwinfo.SharedMemory.Net` 2.1.0 and HWiNFO Shared Memory. Windows 7 SP1 is out of support; this build is a compatibility target, not a currently supported or security-maintained OS recommendation. It requires the relevant Windows 7 SP1 servicing prerequisites and HWiNFO64.

## Security notes

Use only on a trusted private LAN. The share endpoints require a pairing token, are read-only, and reject remote clients outside private/link-local address ranges. Windows only exposes the folder explicitly selected in the desktop UI. Android only exposes the folder explicitly selected through the system folder picker and automatically stops at the chosen timeout unless unlimited was selected.


## V2.1.7 playback smoothness fix

- Pause the 1-second PC hardware metrics polling loop while the user is on the clock/weather, dynamic wallpaper, or LAN Share page. Poll immediately when returning to the hardware monitor page.
- Ignore any in-flight metrics response after navigating away from the hardware monitor page, preventing hidden monitor tiles and trend graphs from being updated over the video surface.
- Update the clock text only when its displayed value changes; date, weather, and detail labels are no longer reset every second.
- No video transcoding, frame-rate reduction, or change to the selected video files.
