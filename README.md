# Live Face Recognizer - Photo Person Scanner Android App

ScanMe is an Android application that scans any user-selected photo folder on your device, detects people using Google ML Kit on-device face detection, and notifies you with the results.

## ✨ Features
- 📂 **Storage Access Framework Folder Picker**: Select any folder on your device with persistable URI permissions. Change folders at any time.
- 👤 **On-Device People Detection**: Powered by Google ML Kit Face Detection. 100% offline, privacy-safe, with zero cloud dependency.
- 🔔 **Instant Notifications**: Sends Android system notifications whenever people are discovered in photos within the monitored folder.
- 🔄 **Periodic Background Scanning**: Uses Android WorkManager to monitor the folder in the background for new photos.
- 🖼️ **Results Gallery**: In-app list with image thumbnails, filename, detection timestamps, and face count badges. Tap any photo to open it.
- 🚀 **Automated CI/CD**: Automatic APK build and release generated on every push via GitHub Actions.

## 📦 Download APK
Download the latest APK directly from the [Releases](https://github.com/Chillbroz005/scan_me/releases) tab:
- `ScanMe-latest.apk`
