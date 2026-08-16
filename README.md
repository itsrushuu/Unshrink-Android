# Delete When Unzip — Android 📦🗑️

**Extract massive archives (ZIP, RAR, TAR) on your phone, even if you're low on storage space.**

Normally, if you want to unzip a 10GB file, you need 20GB of total space (10GB for the ZIP + 10GB for the extracted contents). **Delete When Unzip** changes that by physically deleting parts of the source ZIP as it extracts, so you only ever need a small amount of extra space.

---

## 🚀 Download & Install

1.  Go to the **[Releases](https://github.com/itsrushuu/DeleteWhenUnzip-Android/releases)** page.
2.  Download the latest `app-debug.apk`.
3.  Open the file on your Android phone.
4.  If prompted, allow your browser to **"Install unknown apps"**.
5.  Open the app and start unzipping!

---

## ✨ Features

-   **Zero-Double-Space Extraction:** Perfect for 100GB+ game archives or ROMs.
-   **Multi-Format Support:** Handles ZIP, RAR, RAR5, and TAR files.
-   **Password Support:** Supports encrypted/password-protected archives.
-   **Background Processing:** Extraction continues even if you switch to another app (via a Foreground Service).
-   **Live Progress:** Shows extraction speed (MB/s) and estimated time remaining.

---

## 📖 How to Use

1.  **Choose Archive:** Select the ZIP/RAR file you want to extract.
2.  **Choose Output Folder:** Pick an **empty** folder where you want the files to go.
3.  **Password (Optional):** Enter the password if the ZIP is encrypted.
4.  **Start:** Hit "Start Extraction" and watch your storage space stay safe!

> [!WARNING]
> **Important:** Because this app deletes the source file as it goes, if you cancel an extraction midway, the original ZIP file will be unusable. Only use this if you intend to keep the extracted files and delete the ZIP anyway!

---

## 🛠️ Technical Details (For Developers)

This app is a Kotlin/Compose port of the desktop "Delete When Unzip" algorithm. It uses a custom **Shift-Truncate** engine.

-   **Engine:** Powered by a JNI wrapper around `libarchive`.
-   **Algorithm:** It registers custom read/skip callbacks to libarchive. Every ~256MB consumed, it physically shifts the remaining data to the front of the file and truncates the tail on disk.
-   **Sequential-Only:** It deliberately avoids seek-callbacks to force libarchive into a streaming mode, making "delete from the front" safe.
-   **Tech Stack:** Kotlin, Jetpack Compose (Material 3), Coroutines, and Foreground Services.

### Building from Source
1.  Clone this repo.
2.  Open in **Android Studio Meerkat** (or newer).
3.  Ensure you have **AGP 9.3+** and **SDK 36** installed.
4.  Build and run!

---

## 🤝 Credits
Original idea and desktop implementation inspired by the "Delete When Unzip" concept. Android port maintained by [itsrushuu](https://github.com/itsrushuu).
