# UDM – Legal Notice

_Last updated: 15 December 2026_

This page explains the project's legal position and policies. It is **not legal advice**. For your own situation, ask a lawyer qualified where you live.

- [Copyright and DRM policy of this project](#copyright-and-drm-policy)
- [Rights holders](#rights-holders)
- [Things to know in some countries](#things-to-know-in-some-countries)
- [Trademarks](#trademarks)
- [Third-party software](#third-party-software)
- [License and warranty](#license-and-warranty)

---

## Copyright and DRM policy
UDM is a general-purpose download manager with many lawful uses. Examples: resumable downloads of software and large files, saving your own uploads, Creative Commons and public-domain material, offline access and accessibility. The project is run by these rules:

1. **No circumvention.** UDM does not contain, and will not accept, code that decrypts, removes or gets around DRM, encryption, paywalls, subscription checks or other access controls. Features or pull requests whose main purpose is to get around such measures will be declined and removed.
2. **No promotion of infringement.** The project does not advertise, encourage or give instructions for using UDM to infringe copyright. It does not name or link copyrighted works as things to download. Documentation and examples use the user's own content, public-domain or Creative Commons material, or test files made by the project.
3. **No content.** The developers do not host, store, provide, select, index, link to or distribute content that can be downloaded with UDM. There is no catalogue, search, sharing or upload feature, and no server between users and websites.
4. **No knowledge or control of use.** UDM runs entirely on the user's device and sends nothing to the developers ([Privacy Policy](PRIVACY.md)). The developers cannot see or control what an individual user downloads.
5. **Clear rules for users.** Users must agree to the [Terms of use](TERMS.md) when the apps first start. The terms make users responsible for their downloads, forbid infringement and circumvention, and contain the developers' disclaimers.
6. **Respect for protection where it exists.** Protected streams (DRM) are not downloadable with UDM. UDM's Android screen recorder respects Android's protection flag: protected video records black.
7. **Test data.** Automatic tests download test files made by the project and freely licensed material. Third-party pages are only used to check that pages and lists can be *read*, not to collect their content.

## Rights holders
If you hold rights in content and believe this repository itself contains material that infringes your rights, or code that breaks the rules above, contact the maintainers by opening an issue at https://github.com/PixelMonkLab/UDM-Universal-Download-Manager-/issues (don't include confidential information), or use [GitHub's DMCA process](https://docs.github.com/site-policy/content-removal-policies/dmca-takedown-policy). Please include:
- the specific file or code in this repository you are concerned about,
- the work concerned and your relationship to it,
- why you believe it is unlawful, and how to contact you.

Valid reports will be reviewed promptly. Material in this repository that is shown to infringe will be removed. Please note what the maintainers **cannot** do:
- remove content from third-party websites,
- see or control what individual users download, or
- give out user data, because none is collected.

If a notice is believed to be mistaken (for example, a claim that ordinary download code "circumvents" protection when it does not), the maintainers may respond or file a counter-notice through GitHub's process.

## Things to know in some countries
Laws about downloading, private copying and getting around protection differ widely between countries and change over time. Here are some examples, not a complete list. In each case, *you* are responsible for checking the law that applies to you:

- **Everywhere:** downloading or sharing protected works without permission or a legal exception can be copyright infringement. Website terms often forbid downloading.
- **United States:** getting around technical protection measures is prohibited by 17 U.S.C. § 1201 (DMCA), with narrow exceptions. Courts look at whether a tool has substantial lawful uses, and at whether its distributor *encouraged* infringement. UDM therefore does not promote infringing uses.
- **European Union:** member states protect technological measures (Directive 2001/29/EC, Art. 6). Private-copy exceptions, where they exist, generally require a lawful source.
- **Germany:** courts in Hamburg have held that YouTube's technical measures are a protection measure, and that offering or helping to distribute tools that download from YouTube can be unlawful (§ 95a UrhG). Users in Germany should not use UDM to download from such services without the rights holder's permission.
- **United Kingdom:** the Copyright, Designs and Patents Act 1988 protects technological measures (ss. 296ZA ff.). Its personal-copy exception is very limited.
- **India:** the Copyright Act, 1957 makes getting around an effective technological measure *with the intention of infringing* an offence (s. 65A), and also covers infringement (s. 63). The IT Act 2000 and the Digital Personal Data Protection Act 2023 apply to misuse of other people's data.
- **Other countries** (for example Canada, Australia, Japan, Brazil, China, Russia, South Korea, the UAE) have their own rules on copying, anti-circumvention and online content. Some of them apply criminal penalties.

If the law where you are doesn't allow a download, don't make it.

## Trademarks
"UDM" and "Universal Download Manager" are the names of this project. UDM is independent and is **not affiliated with, endorsed by or sponsored by** YouTube, Google, Pinterest, Meta, Instagram, Facebook, X, TikTok, Vimeo, Mozilla, Apple, Microsoft, or Tonec Inc. (maker of Internet Download Manager, "IDM"). All other names, logos and trademarks belong to their owners. They are used only to describe compatibility or comparison, which does not imply any endorsement.

## Third-party software
UDM is built on these open-source projects, each under its own license:

| Software | Used for | License |
|---|---|---|
| [yt-dlp](https://github.com/yt-dlp/yt-dlp) | Video engine (desktop and Android) | The Unlicense (public domain) |
| [FFmpeg](https://ffmpeg.org) (via [imageio-ffmpeg](https://github.com/imageio/imageio-ffmpeg) on desktop) | Merging, converting, trimming | LGPL-2.1+ / GPL-2.0+ (depending on the build) |
| [youtubedl-android](https://github.com/yausername/youtubedl-android) | yt-dlp, Python and FFmpeg on Android | GPL-3.0 |
| [Qt for Python (PySide6)](https://www.qt.io/qt-for-python) | Desktop windows | LGPL-3.0 |
| [Flask](https://flask.palletsprojects.com) / Werkzeug | Local engine for the add-on and phone page | BSD-3-Clause |
| [Deno](https://deno.com) (via yt-dlp) | Running website scripts for the video engine | MIT |
| [certifi](https://github.com/certifi/python-certifi) | Trusted certificate list | MPL-2.0 |
| [qrcode](https://github.com/lincolnloop/python-qrcode) | QR code for the phone page | BSD |
| [Jetpack Compose / AndroidX](https://developer.android.com/jetpack), [Kotlin](https://kotlinlang.org), [Coil](https://coil-kt.github.io/coil/) | Android app | Apache-2.0 |
| [Nuitka](https://nuitka.net), [PyInstaller](https://pyinstaller.org) | Building the desktop app | Apache-2.0 / GPL-2.0 with bootloader exception |

The full license texts come with each package. The source code of UDM and of these components is publicly available, as their licenses require.

## License and warranty
UDM is free software, licensed under the **[GNU General Public License v3.0](LICENSE)**. You can redistribute and/or modify it under that license.

UDM is distributed in the hope that it will be useful, but **WITHOUT ANY WARRANTY**; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GPL and the [Terms of use](TERMS.md) for the full disclaimer of warranty and limitation of liability.
