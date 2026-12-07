# UDM – Privacy Policy

_Last updated: 28 November 2026 · applies to the UDM app and the UDM browser add-on (v1.1.3 Beta)_

**Short version: UDM doesn't collect, sell or send your data anywhere. Everything stays on your own computer.**

## What the add-on does with data
The UDM add-on only talks to the **UDM app running on your own computer** (address `127.0.0.1`, which never leaves your computer).

- **Links and page addresses:** when you click Download, the add-on gives the link (and the page it came from) to the UDM app so it can download the file.
- **Cookies of the site you're downloading from:** only when UDM takes over a download, the add-on passes that site's cookies to the UDM app. This lets downloads that need you to be logged in work, the same way the browser itself would download them. These cookies are only kept in memory for that download. They are never written to disk and never sent anywhere else.
- **Settings:** your choices (quality, notifications, and so on) are stored in the browser's own storage on your computer.
- **Download list:** the UDM app keeps a list of your downloads in a file on your computer, so you can resume, open or delete them.

## What UDM never does
- No accounts, no analytics, no tracking, no ads.
- No data is sent to the developer or to any third party.
- No browsing history is collected. The add-on only looks at network requests to spot video streams and downloads on the page you're on, and it forgets them when you leave the page.

## Network connections the UDM app makes
- To the websites you choose to download from.
- Once a day, to `pypi.org`, to update its download engine (yt-dlp). Only a version check and the download of the engine.

## Phone access
If you switch on "Use on phone", phones on your Wi-Fi that have the secret QR link can use UDM on your computer. It's off by default, and you can switch it off or make a new secret link at any time.

## UDM for Android
- Downloads are saved on your phone (Movies/UDM, Music/UDM, Download/UDM). Nothing is uploaded anywhere.
- Logins you make in UDM's built-in browser stay on your phone. UDM uses them only to download from that same site.
- "Display over other apps" is used only to show the floating UDM bubble. When you tap the bubble, the "UDM download" tile or Paste, UDM reads the link you copied, to find that video. UDM doesn't read the clipboard at any other time.
- "Record the screen" (for videos without a link) records only after you allow it in Android's own dialog, and only until you tap Stop. Recordings are saved on your phone. The microphone permission is how Android names permission to record the sound that is playing.
- "Catch Firefox downloads" opens a connection that only apps on the same phone can reach (127.0.0.1:5757). It only accepts the UDM add-on.
- Network connections: the websites you download from; GitHub, to check for UDM updates (every 6 hours) and for video-engine (yt-dlp) updates (once a week).

## Contact
Questions: open an issue at https://github.com/PixelMonkLab/UDM-Universal-Download-Manager-/issues
