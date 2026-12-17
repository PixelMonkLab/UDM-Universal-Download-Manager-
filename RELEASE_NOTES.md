## UDM 1.1.6 Beta

- 🗂️ **Category folders**: downloads are sorted by themselves into folders inside your download folder – **Video, Music, Documents, Compressed, Programs, Images, Other** – and each folder is made the first time it's needed. Playlists and Pinterest boards go into their own folder inside Video / Music / Images. A link without a file name is sorted once UDM learns its real name. A folder you pick yourself is always kept, and *Options → Sort into category folders* turns it off.
- ⬆️ **Update the browser add-on with one button**: *UDM add-on → Settings → Add-on updates → Update*. The UDM app downloads the new add-on from GitHub (size and SHA-256 fingerprint checked), puts it in the add-on folder and the add-on restarts with it – no removing and reinstalling. A banner and a notification tell you when a new version is out. Add-ons installed from a store update through the store.

## UDM – Universal **Download** Manager · v1.1.5 Beta

### 🆕 What's new in 1.1.5
- 📋 **Playlist** and 📌 **Board** buttons (desktop toolbar and phone Home): one click to download a whole playlist or a complete Pinterest board.
- 🧩 **Browser add-on too**: new 📋 Playlist and 📌 Pinterest board buttons in the add-on. On a playlist or board page it offers **"Download this whole playlist / board"**; tick the items you want and download them in one go.
- 🔘 **Easy on/off for the ⬇ button over videos**: one switch at the top of the add-on, "Turn off on this site", and the ✕ on the button now offers *Hide for this video · Don't show on this site · Turn off everywhere*.
- 🌍 **Playlists from any website**: YouTube, Bilibili (multi-part videos and collections), Vimeo, SoundCloud, channels and more are recognised by themselves. Opened one video of a playlist? Only that one is ticked, and "Select all" gets them all.
- 💾 **"Save download" window** before a download from your browser starts: choose the folder, name and category, then **Start download** (or **Download later**). It can remember a folder per category. You can switch it off in Options.
- ✅ **"Download complete" window** with **Open** and **Show in folder**. A whole playlist or board gets just one window at the end.
- 💼 **LinkedIn**: videos from more kinds of LinkedIn links now download, including short `lnkd.in` links and posts behind the sign-in wall.
- ⚡ **Always the newest download engine**: UDM checks for a new yt-dlp by itself (every start, then every few hours) and switches to it quietly. When a site changes, UDM updates the engine and tries again automatically.
- 🧾 **Activity log**: Help → Activity log (phone: Settings → Activity log) shows what UDM did in the background. It stays on your device and never contains logins.
- 📱 **New phone design**: Home / Downloads / Settings tabs, and a floating ball like AssistiveTouch with a quick menu (Download copied link · Record screen · Browser · Downloads).
- ⚖️ First-start agreement, Terms of use, a stricter Privacy policy and the GPL-3.0 license.
- 🐞 Fixes: some "couldn't read this link" messages never showed up; clearer messages when a site turns requests away; no update offer before the file for your computer is ready.

### What was new in 1.1.4
- 📋 **Download a whole playlist in one go:** paste a YouTube playlist (or a channel, a Vimeo showcase …) and UDM lists every video with its length. Tick the ones you want (all are ticked), choose one quality for all (or Audio MP3), click **Download N items**. Saved in a folder named after the playlist, numbered in playlist order if you like.
- 📌 **Download a complete Pinterest board:** paste the board's link and get every pin – videos *and* pictures. Pictures are saved in their **full original size**. Filter *Only videos / Only pictures*, everything lands in a folder named after the board.
- A single YouTube video that you opened from a playlist offers **"show the whole playlist"**.
- 📱 Android: the same lists in the "Download with UDM" panel (bubble, Share → UDM, browser); boards and playlists get their own Gallery album; single Pinterest picture pins can be downloaded too; one notification per board/playlist instead of one per item.
- 🐞 Fixed: two downloads with the same file name at the same time could get in each other's way (one failed). Now the second one is saved as "name (2)".

### What was new in 1.1.3
- 📱 **NEW: UDM for Android** – a real phone app with the same download engine as desktop UDM (no computer needed):
  - **Floating UDM bubble over every app**, like a screen recorder's bubble. Copy a video's link in Instagram, YouTube, TikTok, Facebook, X or any app, tap the bubble, and the **"Download with UDM" panel** opens right over the app with the video's name, length and **quality list** (1080p · 720p · Audio MP3 …).
  - **Share → UDM** from any app, **"Open with UDM"** for file links, and a **Quick Settings tile** ("UDM download").
  - **UDM's own browser**: every download you start there goes to UDM, a **Download this video** button appears when a page has a video, and sites you log in to (Instagram, Facebook…) can be downloaded from.
  - **Firefox for Android**: turn on *Catch Firefox downloads* in the app and install the UDM add-on in Firefox – its downloads go to UDM.
  - **Download manager like IDM:** several connections per file, pause / resume (also after closing the app or restarting the phone), progress in the notification with Pause / Cancel, slows down by itself when a server allows fewer connections.
  - Videos are saved to the **Gallery (Movies/UDM)**, music to **Music/UDM**, everything else to **Download/UDM**.
  - **Updates itself** from GitHub and shows what's new; the video engine (yt-dlp) updates itself every week so sites keep working.
- Firefox add-on: on **Firefox for Android** it now catches downloads and sends them to the UDM phone app.
- **"Download this video" on every website, like IDM:** when a video plays (or you point at it), a **Download this video** button appears on the video. Click it to see the **qualities** you can download – e.g. 1080p · 5.6 Mbps, 720p · 2.8 Mbps – plus **Audio only (MP3)** and **Trim / more options**. Works with streamed videos, normal video files and videos inside embedded players. The file is saved under the video's name.
- Turn it on or off in the add-on: Settings → *Show "Download this video" on videos on every website*. (YouTube, Instagram and Pinterest keep their own Download button.)
- Updated the add-on's help texts for the UDM desktop app.

### What's new in 1.1.2
- **Fixed on Mac: "Couldn't check for updates (CERTIFICATE_VERIFY_FAILED)".** Updates now work on every Mac. **Mac users on 1.1.1: download this version once by hand** – after that UDM updates itself.
- Fixed on Mac: video thumbnails didn't show in the Video downloader.
- UDM now trusts both the computer's own security certificates and its built-in ones, so it also works on networks and with antivirus programs that check secure connections.
- The **Updates** button is always in the toolbar: it checks for a new version, and says "Update 1.x" when one is ready.
- Clearer message when UDM can't reach GitHub to check for updates.
- Dates in the list are shorter, so they're no longer cut off ("30 Nov" instead of "30 …026").
- Videos from plain links are saved as "name.mp4" instead of "name [name].mp4".

### What's new in 1.1.1
- **Automatic updates:** UDM checks GitHub for new versions (once a day, or Help → Check for updates). Click **Update now**: UDM downloads the update, checks it, pauses your downloads, updates itself and restarts – then shows **what's new**. Your downloads continue where they stopped. The browser add-on (manual install in Chrome/Edge/Brave/Opera) reloads itself with the new version too.
- **Every browser download goes to UDM**, any file type (images, web pages, text and more), not only some. Only files the web page creates itself (blob links) stay in the browser.
- **Download catching is more reliable**, even when the add-on was asleep in the background: a second safety net takes over a download a moment later if the first catch was missed.
- **"UDM isn't running" notice:** if the UDM app is closed, the add-on tells you instead of silently leaving the download to the browser. The UDM app now starts with your computer by default (you can turn this off in Options → App).
- **Found videos show their details:** the video's **name**, **quality** (e.g. 360p – 1080p), **bitrate** (e.g. 5.6 Mbps) and **length**, or "Live". A **quality picker** lets you choose which resolution to download, and the file is saved under the video's name.
- Fixed: the main playlist of a stream (the one with all the qualities) could go missing from the list.
- Firefox add-on: signed by Mozilla, so it stays installed and updates itself.

### What's new in 1.1.0
- **A real desktop app for Windows and Mac.** UDM now has its own native window, so you no longer need a browser tab. No Python needed on Mac any more either.
- **Keeps downloading when you close the window.** UDM stays in the tray (Windows) or the menu bar (Mac).
- **Quitting pauses your downloads**, and they **continue by themselves** the next time you open UDM. Downloads you stopped yourself stay stopped.
- **Refresh download address, like IDM.** When a download link expires, UDM asks for a fresh one by itself: open the download page and click the link again, or paste the new link. UDM continues from where it stopped and checks that it's the same file.
- **Start UDM when I log in** (Options → App), and Windows / Mac notifications when downloads start and finish.
- **The browser add-on opens the UDM window** instead of a browser tab when the desktop app is running.
- UDM's own code is compiled to machine code in the app.
- **To update:** quit the old UDM, then replace it with the new download. In your browser's extensions page, click **↻ Reload** on UDM.

### ⬇ Which file do I need?
| You have | Download | Then |
|---|---|---|
| **Windows** | **UDM-Windows.zip** | Unzip → open the UDM folder → double-click **UDM.exe**. |
| **Mac with Apple Silicon** (M1, M2, M3, M4…) | **UDM-Mac-AppleSilicon.zip** | Unzip → drag **UDM** to Applications → right-click it → **Open** (first time only). |
| **Mac with Intel** | **UDM-Mac-Intel.zip** | Same as above. |
| **Linux** (or any computer with Python) | **UDM-Linux.zip** | Unzip → run `bash start-mac-linux.sh` (browser version). |
| **Android phone** (most phones) | **UDM-Android-arm64.apk** | Open it on the phone → allow "Install unknown apps" for your browser/Files → **Install**. |
| Android phone (older, 32-bit) | **UDM-Android-arm32.apk** | Same. If arm64 says "app not compatible", use this one. |
| Browser add-on (Chrome, Edge, Brave, Opera) | **UDM-addon-chrome-manual.zip** | Easiest: in UDM click **🧩 Browser add-on** |
| Browser add-on (Firefox) | **UDM-addon-firefox.zip** | In UDM click **🧩 Browser add-on** |

_Store packages (`UDM-addon-edge.zip`, `UDM-addon-chrome-store.zip`) are for publishing to the add-on stores._

### What's inside
- 🎬 **Video downloader:** YouTube, Instagram, Pinterest and streamed (blob) videos, up to 4K, MP3, trim, subtitles, batch.
- 🖥 **Desktop app:** native window, tray / menu bar, pauses on quit and continues on the next start.
- 🗂 **Download manager like IDM:** any file, several connections at once, pause and resume (even after a restart), queue, speed limit, categories.
- 🧩 **Browser add-on:** a Download button on the page, docks in the side panel, notifications, takes over browser downloads.
- 📱 **Android app:** floating bubble over every app, Share → UDM, own browser, quality panel, background downloads.
- 📲 **Phone page:** scan a QR code and download on any phone (also iPhone) through your computer (same Wi-Fi).

**Windows:** the first time, Windows may say "Windows protected your PC". Click **More info → Run anyway**.
**Mac:** the first time, right-click UDM → **Open**. If macOS says it can't verify UDM, click **Done** (not Move to Trash) and see HOW TO USE - Mac.txt.

Only download content you own or have permission to save.
