# UDM – Privacy Policy

_Version 2 · Last updated: 15 December 2026 · Applies to the UDM desktop app (Windows, Mac, Linux), the UDM Android app, the UDM browser add-ons (Chrome, Edge, Brave, Opera, Firefox, Firefox for Android) and the UDM phone page._

**Short version: UDM collects no personal data. It has no accounts, analytics, tracking, advertising, crash reporting or telemetry. Nothing about you or your downloads is ever sent to the developers or sold to anyone. Everything UDM keeps stays on your own device, and you can delete it at any time.**

---

## 1. Who is responsible
UDM is free, open-source software that runs entirely on your own device. The developers ("we") **do not operate any server, service or database that receives data from UDM**. We therefore do not collect, receive, store, process, share or sell personal data from UDM users. Under data-protection laws such as the EU/UK GDPR, India's Digital Personal Data Protection Act 2023, California's CCPA/CPRA and Brazil's LGPD, we are not a "controller" or "data fiduciary" for data UDM handles on your device. That data is under your control only.

## 2. What UDM keeps on your device (and only there)
| Data | Why | Where | How to delete |
|---|---|---|---|
| Your settings (download folder, quality, options) | To remember your choices | Desktop: `~/.udm/` (in your user folder). Android: the app's private storage. Add-on: the browser's extension storage | Delete the folder / uninstall the app / remove the add-on |
| Your download list (link, file name, folder, progress, status) | To show, pause, resume, open and retry downloads | Same as above | "Remove" / "Clear finished" in UDM, or delete the folder |
| Unfinished parts of downloads | To resume where a download stopped | Next to the file (`.part`) / app storage | Cancel the download |
| Logins of websites, **only if you use them** | So downloads that need you to be logged in work | Desktop, add-on: the add-on passes that site's cookies for a download it hands over; they are kept **in memory for that one download** and never written to disk. Desktop, "Login from" option: only if **you** pick a browser there, UDM reads that site's login cookies from that browser's cookie store on your computer, for that download only. Android: the built-in browser keeps its cookies in the app's private storage; for a download, a copy limited to that site is made and **deleted right after** | Log out in the site; Android: clear the app's storage or uninstall |
| A small app log (errors, versions) | To help you report problems | Desktop: `~/.udm/` | Delete the file |
| Your downloaded files | That's the point of UDM | The folders you choose (Downloads/UDM, Movies/UDM, Music/UDM, Pictures/UDM…) | Delete the files |

UDM never uploads any of this anywhere.

## 3. Network connections UDM makes
UDM only connects to these places:
1. **The websites you choose to download from.** UDM contacts them the same way your browser would, and they see what any visitor shows them, such as your IP address and a browser-like user agent. Their own privacy policies apply.
2. **GitHub** (`api.github.com`, `github.com`, `objects.githubusercontent.com`, `raw.githubusercontent.com`):
   - checking for a newer UDM version and downloading it. Desktop: about once a day, which you can switch off; Android: every 6 hours.
   - reading the current add-on store links.
   - Android: updating the video engine (yt-dlp), once a week.

   These requests contain no personal data beyond what any internet request contains (your IP address, sent to GitHub). [GitHub's privacy statement](https://docs.github.com/site-policy/privacy-policies/github-general-privacy-statement) applies.
3. **PyPI** (`pypi.org`, `files.pythonhosted.org`). Desktop only: up to once a day, to update the video engine (yt-dlp). [PyPI's privacy notice](https://policies.python.org/pypi.org/Privacy-Notice/) applies.
4. **Your own computer only** (`127.0.0.1:5757`): the add-on and the desktop app talk to each other on your own computer. On Android, the Firefox add-on talks to the UDM app on the same phone. This connection never leaves the device.
5. **Your own Wi-Fi, only if you switch on the phone page:** phones on your network that have the secret QR link can use UDM on your computer. It is off by default, and you can switch it off or make a new secret link at any time.
6. **Pages you open in UDM's Android browser.** It starts on a search engine page (google.com), which you can change by typing any address. Those sites' privacy policies apply.

UDM has **no** analytics, advertising, crash-reporting or tracking libraries, and makes **no** other connections.

## 4. The browser add-on
- It only talks to the UDM app on **your own device** (`127.0.0.1`).
- **Links and page addresses:** when you click Download, or when UDM takes over a browser download, the add-on gives that link (and the page it came from) to the UDM app.
- **Cookies:** only for a download that UDM takes over, the add-on passes **that site's** cookies to the UDM app. That way, downloads that need your login work, just like in the browser. They are kept in memory for that download only.
- **Video detection:** to show "Download this video", the add-on looks at media requests and video elements **on the page you are on**. It forgets them when you leave the page. It does not collect browsing history.
- **Settings** are kept in the browser's own extension storage.
- Store disclosure (Chrome Web Store / Firefox Add-ons): the add-on does not sell or transfer user data to third parties, does not use it for purposes unrelated to downloading, and does not use it for credit or lending decisions.

## 5. Android permissions, and why
| Permission | Used for | Used only when |
|---|---|---|
| Internet / network state | Downloading | You download something |
| Notifications | Download progress, finished/failed messages | Downloads are running |
| Display over other apps | The floating UDM bubble | You switch the bubble on |
| Foreground service (data sync, special use, media projection, microphone) | Keeping downloads, the bubble and screen recording running in the background, as Android requires | Those features are on |
| Clipboard (no permission needed) | Reading the link you copied | Only when **you** tap the bubble, the "UDM download" tile or Paste |
| Record audio + screen capture | "Record the screen" for your own content with no link. Records the sound that's playing; Android calls this the "microphone" permission | Only after you allow it in Android's own dialog, until you tap Stop |
| Install apps | Installing UDM updates | Only when **you** tap Update |
| Storage (Android 8–9 only) | Saving files to Downloads, Movies, Music and Pictures | Saving a download |

## 6. Children
UDM is not directed at children and collects no data from anyone, including children. Minors should use UDM only with a parent's or guardian's permission (see the [Terms of use](TERMS.md)).

## 7. Your rights
Because the developers hold **no** personal data about you, there is nothing for us to give you a copy of, correct or delete. You control all data UDM keeps, on your own device (see section 2), and you can delete it at any time by removing it or uninstalling UDM. For data that websites, GitHub or PyPI have about you, contact them directly.

## 8. Security
- Downloads and updates use HTTPS wherever the website supports it.
- Every UDM update is checked against its SHA-256 fingerprint before it is installed.
- The local connection between the add-on and the app only accepts requests from this device and from the UDM add-on.
- The phone page is protected by a secret key.
- No software is perfectly secure. Keep UDM updated.

## 9. Changes
If this policy changes, the new version is published here, with a new version number and date. Any change that would make UDM collect personal data would be announced clearly in the release notes, and would need your consent before it applies. We don't plan any such change.

## 10. Contact
Questions about privacy: open an issue at https://github.com/PixelMonkLab/UDM-Universal-Download-Manager-/issues. Please don't post personal information there.
