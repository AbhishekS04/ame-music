<div align="center">

<br/>
<br/>

<img src="logo/ame-logo.png" alt="Ame app icon" width="200" />

# Ame

### Aesthetic YouTube Music Client

<br/>

[![Latest release](https://img.shields.io/github/v/release/AbhishekS04/ame-music?style=for-the-badge&labelColor=0d1117)](https://github.com/AbhishekS04/ame-music/releases)
[![License](https://img.shields.io/github/license/AbhishekS04/ame-music?style=for-the-badge&labelColor=0d1117)](https://github.com/AbhishekS04/ame-music/blob/main/LICENSE)
[![Downloads](https://img.shields.io/github/downloads/AbhishekS04/ame-music/total?style=for-the-badge&labelColor=0d1117)](https://github.com/AbhishekS04/ame-music/releases)

<br/>

[**Download**](#download) · [**Features**](#features) · [**Web & Extension**](#web--extension) · [**Contributing**](#contributing) · [**Disclaimer**](#disclaimer) · [**Credits**](#credits)

<br/>

</div>

> [!IMPORTANT]
> Ame is not affiliated with, endorsed by, or connected to YouTube or Google in any way. Use it at your own discretion.

---

<div align="center">

<img src="Banner.png" alt="Ame banner" width="100%" />

<h1><a id="features"></a>Features</h1>

<table>
  <tr>
    <td width="50%" valign="top">

#### Playback
- **Search, browse and play** anything available on YouTube Music.
- **Hi-Res lossless audio** — FLAC/ALAC from a configured module source, with YouTube Music as fallback.
- **Gapless playback with true crossfade**, adjustable 0–12s.
- **Automix [Beta]** — DJ-style transitions with beat-matching and tempo-stretching.
- **Offline downloads** — save tracks with embedded metadata.
- **Local music library** integration.
- **Background playback** via a proper foreground media session.
- **Apple-like lyrics animation** — credit to [binimum](https://github.com/binimum/am-lyrics).

#### Connectivity & Accounts
- **Sign in with your Google account** for personalized content.
- **Spotify integration** — connect your account to play your playlists and Liked Songs.
- **Discord Rich Presence** — in-app login, live track/artist/album and progress.
- **Scrobbling** to Last.fm and ListenBrainz.
- **Pluggable sources** — add, edit, test and health-check module sources. None is preconfigured; see [Addons](docs/ADDONS.md) for links you can add yourself.
- **Listen Together** — synchronized parties with friends, hosted on your own server or a shared one.

    </td>
    <td width="50%" valign="top">

#### Experience
- **Animated album canvas** — motion artwork on the now-playing screen.
- **Word-synced lyrics** — word/syllable-level highlighting from multiple sources.
- **Lyrics providers** — credit to [lrc.red](https://lrc.red), [BiniLyrics](https://github.com/binimum), [BetterLyrics](https://github.com/better-lyrics/better-lyrics), [PaxSenix](https://lyrics.paxsenix.org), [LyricsPlus](https://github.com/ibratabian17/YouLyPlus), [SimpMusic](https://github.com/maxrave-dev/SimpMusic), [Unison](https://unison.boidu.dev), [Megalobiz](https://www.megalobiz.com), [KuGou](https://www.kugou.com), [LRCLIB](https://lrclib.net), [Musixmatch](https://www.musixmatch.com) and [Genius](https://genius.com).
- **Dynamic, artwork-driven theming** — Material palette extracted from album art.
- **Frosted-glass UI** — Telegram-style translucent bars via Haze, Material 3 theming.

#### Controls & Tweaks
- **Per-network audio quality** — separate quality ceilings for Wi-Fi and mobile data.
- **Playback speed control** (0.5×–2.0×) and **skip silence**.
- **Sleep timer** — fixed presets or "stop after this track".
- **System equalizer** integration.
- **Bit-perfect USB exclusive output** — sends lossless tracks to a USB DAC unchanged, at each track's own rate and bit depth. Thanks to [Mornye](https://github.com/mornyeapp/Mornye) for the reference.
- **Stats for nerds** — codec, bit depth, sample rate, and more on the now-playing screen.

    </td>
  </tr>
</table>

</div>

---

<div align="center">

<h1><a id="download"></a>Download</h1>

<a href="https://github.com/AbhishekS04/ame-music/releases" target="_blank" rel="noopener noreferrer"><img src="https://cdn.jsdelivr.net/gh/JMcrafter26/badges@main/src/assets/supported/android/cozy.svg" alt="Download from GitHub Releases" height="55"/></a>
&nbsp;
<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22com.abhishek.ame.music%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FAbhishekS04%2Fame-music%22%2C%22author%22%3A%22AbhishekS04%22%2C%22name%22%3A%22Ame%22%2C%22additionalSettings%22%3A%22%7B%5C%22apkFilterRegEx%5C%22%3A%5C%22%5Eame-%5B0-9%5D%5C%22%2C%5C%22invertAPKFilter%5C%22%3Afalse%2C%5C%22includePrereleases%5C%22%3Afalse%7D%22%7D" target="_blank" rel="noopener noreferrer"><img src="https://img.shields.io/badge/Obtainium-Get%20it%20on-blueviolet?style=for-the-badge&logo=android&logoColor=white" alt="Get it on Obtainium" height="55"/></a>
&nbsp;
<a href="https://f-droid.org/packages/com.abhishek.ame.music/" target="_blank" rel="noopener noreferrer"><img src="https://fdroid.gitlab.io/artwork/badge/get-it-on.png" alt="Get it on F-Droid" height="55"/></a>

Grab the latest signed APK from [GitHub Releases](https://github.com/AbhishekS04/ame-music/releases), add directly via [Obtainium](obtainium/ame.json) (includes Google Cast, Google Drive Backup, Sentry, and Stable/Beta channel switching), or use the pure-FOSS F-Droid build (stable releases only, without proprietary Google Play Services; see [F-Droid setup](docs/FDROID.md)). Sideloading requires enabling "Install unknown apps" for whichever app you download it with.

</div>

---

<div align="center">

<h1><a id="web--extension"></a>Web &amp; Extension</h1>

The companion web player lives at **[amemusic.vercel.app](https://amemusic.vercel.app)**. Install the browser extension from the web player's Extension page to unlock YouTube Music playback, Spotify import and Discord Rich Presence in the browser.

</div>

---

<div align="center">

<h1><a id="contributing"></a>Contributing</h1>

We welcome contributions to Ame! Please review our [Contributing Guide](CONTRIBUTING.md) and [Code of Conduct](CODE_OF_CONDUCT.md) before submitting a Pull Request.

[**Contributing Guide**](CONTRIBUTING.md) · [**Code of Conduct**](CODE_OF_CONDUCT.md) · [**Maintainers**](MAINTAINERS.md) · [**Additional Docs**](ADDITIONAL.md)

### Thanks to all contributors ❤

<a href="https://github.com/AbhishekS04/ame-music/graphs/contributors">
  <img src="https://raw.githubusercontent.com/AbhishekS04/ame-music/contributors/contributors.svg" />
</a>

</div>

---

<div align="center">

<h1><a id="disclaimer"></a>Disclaimer &amp; Legal Notice</h1>

Ame is an independent, community-driven third-party audio player and client. It is **not** associated with Google LLC, YouTube Music, Deezer, Telegram, or any of their parent companies.

* **No Media Hosting:** Ame does not host, upload, or store copyrighted music files. It operates strictly as an interface to scan local device storage or stream media directly from public, public-facing, or user-authenticated APIs.
* **Fair Use & API Usage:** This software is created solely for personal research, educational, and fair-use purposes. The user is entirely responsible for ensuring their usage aligns with their local copyright laws and YouTube Terms of Service.
* **No Ad-Blocking Guarantee:** While Ame focuses on providing a clean listening environment, it does not guarantee permanent bypasses or modifications to commercial third-party platform conditions.
* **Copyleft:** Ame is free software under the GPLv3. The license does not let anyone forbid others from selling or redistributing copies, but any distribution must come with the Corresponding Source under the same license.

</div>

---

<div align="center">

<h1><a id="credits"></a>Credits &amp; Upstream</h1>

Ame is a rebranded derivative of [BitChord](https://github.com/kushagrasinghx/BitChord) by Kushagra Singh, used under the GNU GPLv3. The original copyright notices remain in the source files.

Additional thanks to [binimum](https://github.com/binimum) for the lyrics animation, [Mornye](https://github.com/mornyeapp/Mornye) for the USB DAC reference, and every lyrics, metadata and playback provider credited above.

</div>

---

<div align="center">

<h1><a id="license"></a>License</h1>

This project is licensed under the **GNU General Public License v3.0 (GPLv3)**. See the [LICENSE](LICENSE) file for details.

</div>
