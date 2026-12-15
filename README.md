<p align="center"><img src="store/marquee-1400x560.png" alt="UDM – Universal Download Manager" width="620"></p>

<h3 align="center">Universal <b>Download</b> Manager</h3>
<p align="center">A free, open-source download manager for Windows, Mac, Linux and Android.<br>
Fast downloads of any file, video and audio from the web for offline use, and a browser add-on – all on your own device, with no account and no tracking.</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-blue" alt="License: GPL-3.0"></a>
  <a href="PRIVACY.md"><img src="https://img.shields.io/badge/privacy-collects%20nothing-2ea44f" alt="Privacy: collects nothing"></a>
  <a href="https://github.com/PixelMonkLab/UDM-Universal-Download-Manager-/releases/latest"><img src="https://img.shields.io/github/v/release/PixelMonkLab/UDM-Universal-Download-Manager-?include_prereleases&label=version" alt="Latest version"></a>
</p>

> **⚖️ Use UDM lawfully.** UDM is a tool. **You** decide what you download, and **you** are responsible for following copyright law and the terms of the websites you use. Only download content you own, content that is free to download (public domain, Creative Commons, offered for download), or content you have permission to save. UDM does **not** break DRM or other copy protection. Read the **[Terms of use](TERMS.md)** before using UDM.

---

## ⬇ Download

<p align="center">
  <a href="https://github.com/PixelMonkLab/UDM-Universal-Download-Manager-/releases/latest/download/UDM-Windows.zip"><img src="https://img.shields.io/badge/Download%20for-Windows-0078D6?style=for-the-badge&logo=windows&logoColor=white" alt="Download for Windows" height="44"></a>
  &nbsp;
  <a href="https://github.com/PixelMonkLab/UDM-Universal-Download-Manager-/releases/latest/download/UDM-Mac-AppleSilicon.zip"><img src="https://img.shields.io/badge/Download%20for-Mac%20(Apple%20Silicon)-111111?style=for-the-badge&logo=apple&logoColor=white" alt="Download for Mac with Apple Silicon (M1 and newer)" height="44"></a>
  &nbsp;
  <a href="https://github.com/PixelMonkLab/UDM-Universal-Download-Manager-/releases/latest/download/UDM-Mac-Intel.zip"><img src="https://img.shields.io/badge/Download%20for-Mac%20(Intel)-555555?style=for-the-badge&logo=apple&logoColor=white" alt="Download for Mac with Intel processor" height="44"></a>
  &nbsp;
  <a href="https://github.com/PixelMonkLab/UDM-Universal-Download-Manager-/releases/latest/download/UDM-Android-arm64.apk"><img src="https://img.shields.io/badge/Download%20for-Android-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Download for Android" height="44"></a>
</p>
<p align="center">
  <a href="https://github.com/PixelMonkLab/UDM-Universal-Download-Manager-/releases/latest/download/UDM-addon-chrome-manual.zip"><img src="https://img.shields.io/badge/Browser%20add--on-Chrome%20·%20Edge%20·%20Brave%20·%20Opera-1A8CFF?style=for-the-badge&logo=googlechrome&logoColor=white" alt="Add-on for Chrome, Edge, Brave, Opera" height="36"></a>
  &nbsp;
  <a href="https://addons.mozilla.org/firefox/addon/udm-download-manager/"><img src="https://img.shields.io/badge/Browser%20add--on-Firefox-FF7139?style=for-the-badge&logo=firefoxbrowser&logoColor=white" alt="Add-on for Firefox" height="36"></a>
</p>
<p align="center"><a href="https://github.com/PixelMonkLab/UDM-Universal-Download-Manager-/releases/latest">All downloads and release notes →</a></p>

| You have | Download | Install |
|---|---|---|
| **Windows 10 / 11** | `UDM-Windows.zip` | Unzip → open the UDM folder → double-click **UDM.exe**. First start: "Windows protected your PC" → **More info → Run anyway**. |
| **Mac with Apple chip** (M1–M4) | `UDM-Mac-AppleSilicon.zip` | Unzip → drag **UDM** to Applications → right-click it → **Open** (first time only). |
| **Mac with Intel chip** | `UDM-Mac-Intel.zip` | Same as above. ( → About This Mac shows *Apple M…* or *Intel*.) |
| **Android 8 or newer** | `UDM-Android-arm64.apk` (older 32-bit phones: `…-arm32.apk`) | Open the file on the phone → allow "Install unknown apps" → **Install**. |
| **Linux** | `UDM-Linux.zip` | Unzip → run `start-mac-linux.sh` (needs Python 3.10+). |
| **Browser add-on** | Chrome / Edge / Brave / Opera, Firefox | Easiest: in the UDM app click **🧩 Browser add-on** – it guides you. |

No Python, no account, no sign-up. Step-by-step guides: **[Windows](HOW%20TO%20USE%20-%20Windows.txt)** · **[Mac](HOW%20TO%20USE%20-%20Mac.txt)** · **[Android](HOW%20TO%20USE%20-%20Android.txt)**.

UDM is not in Google Play or Apple's App Store. It is installed from this page and keeps itself up to date.

---

## ✨ What UDM can do

### 📦 Download manager (like IDM), for any file
- **Fast:** splits a file into parts and downloads them over several connections at once. When a part finishes, its connection helps the slower ones ("work stealing").
- **Pause and resume** at any time, even after closing UDM or restarting the computer. Quitting UDM pauses downloads, and they continue the next time it starts.
- **Refresh download address:** when a link expires halfway, UDM asks for a fresh one and continues where it stopped, without starting over.
- **Polite to servers:** when a server says "too many connections", UDM uses fewer and adds them back when the server allows.
- Queue, speed limit, categories (Video, Music, Documents, Compressed, Programs, Images), search, a live map of the parts, a right-click menu, drag and drop, and "open folder".
- Files with the same name never overwrite each other: the second becomes "name (2)".

### 🎬 Video and audio from websites
- Uses the open-source **[yt-dlp](https://github.com/yt-dlp/yt-dlp)** engine and FFmpeg, which work with over a thousand websites.
- Choose the **quality** (up to 4K, where the website offers it) or **audio only** (MP3, M4A, WAV).
- **Trim:** download only a part (for example 1:30 – 2:45).
- Subtitles, cover picture, cover art and title on music files, your own file name.
- "Plays everywhere" mode makes sure the video opens in QuickTime and Windows Media Player.
- Video streams on web pages (HLS / DASH), with quality, bitrate, length and name shown before you download.

### 📋 Playlists and complete Pinterest boards
- Paste a **playlist** link: UDM lists every video with its length. Tick the ones you want (all are ticked), choose one quality for all, then **Download N items**. Files are saved in a folder named after the playlist, numbered in order if you like.
- Paste a **Pinterest board** link: get every pin, videos *and* pictures. Pictures are saved in their full original size. You can choose *only videos* or *only pictures*.
- A single video opened from a playlist offers "show the whole playlist".

### 🧩 Browser add-on (Chrome, Edge, Brave, Opera, Firefox)
- **Takes over browser downloads** and sends them to UDM, with your login for that site, so downloads that need you to be signed in work too. Small files and file types you choose can stay in the browser.
- **"Download this video" button** on videos playing on a web page, with the available qualities, like IDM.
- Side panel, right-click menus ("Download with UDM"), keyboard shortcuts, start/finish notifications.
- **Firefox for Android** is supported: its downloads go to the UDM phone app.

### 🖥️ Desktop app (Windows, Mac, Linux)
- Native windows (Qt). It keeps working in the tray / menu bar when the window is closed.
- Optional start with the computer, so browser downloads can always be handed over.
- **Phone page:** scan a QR code with any phone (also iPhone) on the same Wi-Fi, and the phone uses your computer to download. Off by default; protected by a secret key.
- **Automatic updates** from this page's newest release. Each update is checked (SHA-256 fingerprint) before it is installed, the old version comes back if anything fails, and UDM shows "What's new" afterwards.

### 📱 Android app
- The same download engine as desktop UDM, running **on the phone** (no computer needed).
- **Floating bubble** over other apps, like a screen recorder's bubble: copy a link in any app, tap the bubble, and the **"Download with UDM" panel** opens over the app with the name, length and quality list.
- **Share → UDM** from any app, **"Open with UDM"** for file links, and a **Quick Settings tile**.
- **UDM's own browser:** every download started there goes to UDM, a "Download this video" button appears on pages with video, and you can log in to sites where you have an account.
- **Record the screen** (with the playing sound) for your own content that has no link. Protected apps (DRM) record black: Android blocks that on purpose, and UDM respects it.
- Downloads keep going in the background with a progress notification (Pause / Cancel). Files are saved to the Gallery (Movies/UDM), Music/UDM, Pictures/UDM and Download/UDM.
- Updates itself from this page and shows what's new. The video engine updates itself weekly.

### 🔒 Privacy by design
- No account, no ads, no analytics, no tracking, no telemetry. Nothing is sent to the developers. → [Privacy policy](PRIVACY.md)

---

## ✅ Good uses for UDM
- Saving **your own** videos, streams and uploads (for example, a backup of your channel or posts).
- Content that is **public domain**, under **Creative Commons** or another free license, or offered for download by its owner (lectures, open-source films, government and educational material).
- **Offline viewing** where the law where you live and the website's terms allow it. Examples: on a plane, with a slow connection, or for accessibility (slower playback, subtitles, screen readers).
- Large files and software from sites that allow downloading: faster, resumable downloads that survive a lost connection.
- Archiving, research, journalism and teaching, **within the limits of the law where you live** (for example fair use, fair dealing or a legal exception for teaching or research).

## ⛔ Not allowed
- Downloading, sharing, selling or re-uploading other people's copyrighted work without permission.
- Getting around DRM, paywalls, logins you don't own, or other access controls. UDM has no feature for this and none will be added.
- Downloading private content of other people, or content that harms others (harassment, doxxing, non-consensual intimate content, content exploiting children).
- Anything that is illegal where you are.

Full rules: **[Terms of use](TERMS.md)** · Rights holders: **[Legal notice](LEGAL.md#rights-holders)**

---

## 📸 Screenshots
<p align="center"><img src="store/screenshot-desktop-app.png" width="820" alt="The UDM desktop app"></p>
<p align="center"><img src="store/screenshot-1-download-manager.png" width="820" alt="Download manager"></p>
<p align="center"><img src="store/screenshot-2-button-and-side-panel.png" width="820" alt="Download button and side panel"></p>

---

## 🛠️ For developers

| Part | What it is |
|---|---|
| `udm_main.py`, `udm_qt.py` | The desktop app (native Qt windows, tray / menu bar) |
| `udm_update.py` | Automatic updates from GitHub releases |
| `app.py`, `downloader.py` | The download engine. It also serves the add-on and the phone page, on 127.0.0.1:5757 (only this computer) |
| `ui.html`, `manager.html`, `mobile.html` | Browser version (run with Python) and the phone page |
| `android/` | The Android app (Kotlin, Jetpack Compose; yt-dlp + FFmpeg on the phone) |
| `extension-chrome/`, `extension-firefox/` | The browser add-on |
| `tools/`, `.github/workflows/` | Builds (Nuitka + PyInstaller, Gradle) and automatic tests on Windows, Mac, Linux and an Android emulator |
| `store/` | Add-on store packages, screenshots and texts |

**Run from source:** `pip install -r requirements-desktop.txt` then `python udm_main.py` (desktop app), or `start-windows.bat` / `start-mac-linux.sh` (browser version). Android: open `android/` in Android Studio, or run `gradle assembleDebug`.

**Contributing:** issues and pull requests are welcome. Please don't add features that get around DRM, paywalls or access controls, or that are mainly meant for copyright infringement. Such contributions will be declined. Test data must be your own, public-domain or freely licensed content.

---

## 📄 License, terms and credits
- **License:** [GNU General Public License v3.0](LICENSE). You may use, study, share and change UDM under its terms. UDM comes with **absolutely no warranty**.
- **[Terms of use](TERMS.md)** – your responsibilities when using UDM, and the developers' disclaimer.
- **[Privacy policy](PRIVACY.md)** – UDM collects nothing.
- **[Legal notice](LEGAL.md)** – copyright and DRM policy, contact for rights holders, trademarks, and third-party software.
- Built on open source: [yt-dlp](https://github.com/yt-dlp/yt-dlp) (Unlicense), [FFmpeg](https://ffmpeg.org) (LGPL/GPL), [Qt for Python / PySide6](https://www.qt.io/qt-for-python) (LGPL-3.0), [Flask](https://flask.palletsprojects.com) (BSD-3-Clause), [youtubedl-android](https://github.com/yausername/youtubedl-android) (GPL-3.0) and others. See [LEGAL.md](LEGAL.md#third-party-software).

UDM is an independent project. It is not affiliated with, endorsed by or sponsored by YouTube, Google, Pinterest, Meta, Instagram, Vimeo, Mozilla, Apple, Microsoft, or Tonec (Internet Download Manager). Their names and trademarks belong to their owners and are used only to describe compatibility.
