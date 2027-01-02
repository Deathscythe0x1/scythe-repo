# 🎯 Scythe Cloudstream Repo

A minimal [CloudStream](https://github.com/recloudstream/cloudstream) plugin repository.

---

## 📦 Plugins

| Plugin | Language | Description |
|---|---|---|
| **4KHDHub** | Hindi | Movies, web series, OTT, anime, 4K HDR, Top IMDb and HDPlay4u listings (Android) |
| **AnimeVilla** | Hindi | Dubbed anime series and movies, trending titles, ongoing releases, genres and A–Z |
| **KatWorld** | Hindi | PikaHD, KatmovieHD, MoviesBaba, KatDrama, Katmovie4K and Katmovie18 (18+) |
| **YouTube** | English | Search and play YouTube videos |

---

### AnimeVilla

Select **AnimeVilla** from CloudStream's home provider list. Search by title or browse the episode, movie and genre rows. The extension checks the site's episode mirrors and can read a matching video from a supported ZIP on the device. ZIP playback cannot be cast. If the mirrors and Watch Now player offer no stream for an episode, AnimeVilla searches 4KHDHub for the same title, season and episode in Hindi. These backups are labeled 4KHDHub and work without a separate installation.

### KatWorld

PikaHD checks each episode's mirrors first. If none returns a stream, it can play a matching video inside a directly linked ZIP or ZIP64 archive on the device. The host must support byte ranges, and the video must use stored entries or compatible fixed-size blocks. ZIP playback does not support casting. A ZIP-only season uses the archive index to list episodes.

Katmovie18 is a separate 18+ provider inside KatWorld. To see it, include **NSFW** in CloudStream's preferred media types and select **Katmovie18** from the home provider list. The other KatWorld providers keep their existing media types.

### 4KHDHub playback

The plugin tries smaller 4K encodes first and keeps 1080p available when the site offers it. If a title buffers, select the 1080p source in the player.

On Android, a compatible TBox archive can stream through a temporary, device-only address. This option supports seeking without downloading the entire archive and is unavailable when casting. HDPlay4u playback depends on the site's player exposing a compatible stream.

## ➕ Install

**One-tap (Android):** [Add to CloudStream →](https://deathscythe0x1.github.io/scythe-repo/)

**Manual:** Go to **Settings → Extensions → Add repository** and paste:

```text
https://raw.githubusercontent.com/Deathscythe0x1/scythe-repo/master/repo.json
```

> **Note:** YouTube search uses public [Piped](https://github.com/TeamPiped/Piped) instances, which may occasionally go down. This repository is not affiliated with YouTube, Google, or CloudStream.

---

## 🧰 Tools & Technologies

<p align="left">
  <a href="https://skillicons.dev">
    <img src="https://skillicons.dev/icons?i=kotlin,androidstudio,gradle,github,githubactions&theme=light&perline=5" />
  </a>
</p>

---

## 📄 License

[![GNU GPLv3 Image](https://www.gnu.org/graphics/gplv3-127x51.png)](https://www.gnu.org/licenses/gpl-3.0.en.html)

These extensions are **free software**: you can use, study, share, and modify them as you wish.

They are distributed under the terms of the [GNU General Public License](https://www.gnu.org/licenses/gpl.html) version 3 or later, published by the Free Software Foundation.

---

## ⚖️ DMCA Disclaimer

These extensions function similarly to a standard web browser by fetching video links from the internet.

- **No content is hosted by this repository or the Cloudstream 3 application.**
- Any content accessed is hosted by third-party websites.
- Users are solely responsible for their usage and must comply with their local laws.

If you believe content is violating copyright laws, please contact the **actual file hosts**, **not** the developers of this repository or the Cloudstream 3 app.

---

**Thank You for using Scythe Repo!**
