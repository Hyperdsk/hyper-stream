<p align="center"><img src="branding/hyperstream-icon.svg" alt="Hyper Stream" width="112"/></p>

<h1 align="center">Hyper Stream</h1>

<p align="center">A media center for Mac, Windows, Linux, Android phones and tablets, and Android TV, built on <a href="https://github.com/recloudstream/cloudstream">CloudStream</a>.</p>

**⚠️ Hyper Stream doesn't come with any video sources. You add them by installing CloudStream extensions.**

Hyper Stream is one Compose Multiplatform app that runs on desktop and Android. It loads the same
`.cs3` extensions as CloudStream's Android app, with a new interface made for the mouse, touch and
TV remotes.

## Download

Get the latest builds from [Releases](https://github.com/Hyperdsk/hyper-stream/releases/latest):

| Platform | File | Notes |
| --- | --- | --- |
| macOS, Apple silicon | `-macos-apple-silicon.dmg` | The app isn't notarized, so macOS blocks it the first time: open it once, then choose Open Anyway in System Settings → Privacy & Security. |
| macOS, Intel | `-macos-intel.dmg` | Same as above. |
| Windows | `.msi`, or the portable `.zip` | |
| Linux | `.flatpak`, `.deb`, or the portable `.tar.gz` | Install the Flatpak with `flatpak install --user HyperStream-*.flatpak`. |
| Android phones, tablets and TV | `-android-and-tv.apk` | One APK for all of them. Allow installs from unknown sources. |

On a Mac, this command also removes the block, after you've moved the app to Applications:

```bash
xattr -dr com.apple.quarantine /Applications/HyperStream.app
```

## Features

- **No ads, no analytics.** Some features look titles up online; see [Online services](#online-services).
- **Extensions:** add repositories and install extensions as in CloudStream. On Android they load
  as they are; on desktop they're converted to run on the JVM. "Check what works" finds the ones whose site
  moved or changed.
- **Player:** mpv on desktop, ExoPlayer on Android, both built in, with subtitles, audio tracks, quality and
  source choice, playback speed, and aspect ratio, crop and zoom.
  In a show, scroll down (or swipe up, or press Down on a remote) to pick another episode.
  Chapters show on the seek bar, and the video can go on in a small player while you browse,
  or in a small window on top of other apps when you minimize this one.
- **Touch and TV controls:** double-tap to seek, hold for 2x, swipe for brightness and volume, and a
  screen lock on phones; full remote navigation on TVs.
- **Casting:** play on a Chromecast, Google TV or DLNA smart TV from a computer or phone, with the controls, subtitles
  (Chromecast) and next episode in the app. The app passes the video along, so it has to keep running.
- **Downloads** for watching offline.
- **In-app updates:** a popup says when there's a new version for your platform on GitHub, and downloads it if you
  want. On a Mac the app then replaces itself and restarts, without the warning from the first install. Elsewhere it
  opens the installer.
  Automatic checks are on by default; see Settings → Updates & about.
- **Library and progress:** bookmarks, watch status, Continue watching, and the source each title
  last played from.
- **Google TV home screen:** Continue watching shows as a Hyper Stream row, and in Android's Watch
  Next list.
- **Watch together:** start a room in the player and share its code. Play, pause, skip and the next
  episode are for everyone, with chat and reactions. Each person streams on their own device from
  their own extensions, and is offered the one you use when they don't have it. Line up films and
  episodes in the room's queue to play them in order. No account needed.
- **Discover:** what's popular and what's coming, by genre or by mood. Choose an actor, or search for one, to see
  what they're in.
- **Watch stats:** how much you watched, when and what, in Library. They stay on the device,
  or sync with your account when you sign in, and then count all your devices.
- **Optional sync:** sign in to keep progress, library, watch stats, settings and extensions the same on every
  device, through a small Supabase project ([backend/supabase](backend/supabase/README.md)).
  Repositories added on another device are only added here once you agree, since extensions
  run code.
  Sign in with an email link, a password, or (on a TV) a code shown on your phone or Mac.
  Everything works without it.

## Online services

Besides the extensions you install (which talk to their own sites), Hyper Stream contacts:

| Service | What it gets | When | Turn off |
| --- | --- | --- | --- |
| AniSkip, IntroDB, TheIntroDB, and AniList or Kitsu to find an anime's id | The title's name or IMDb/MyAnimeList id, season and episode number | Playing an episode, to find intro, recap and credits times | Settings, Player, Show skip intro buttons |
| IMDb | The title's name or IMDb id | Opening a title's page, for ratings and reviews | Not separately |
| IMDb's search | The names of a title's actors; what you type in Search | Opening a title's page, for their pictures when the extension has none; searching, to find actors | Not separately |
| Cinemeta, or TMDB | An actor's name, when you choose one | What else they're in | Not separately |
| TMDB, or Wikidata | The title's IMDb id | Opening a title's page, for its age rating and content warnings | Not separately |
| TMDB, or Wikidata | Nothing | Opening Discover, for upcoming films | Not separately |
| TVmaze | Nothing | Opening Discover, for upcoming shows and seasons | Not separately |
| GitHub | Your app version | Checking for updates, about every six hours | Settings, Updates |
| The repositories you added | Nothing | Starting the app or reloading Home, to update installed extensions and list new ones | Remove the repository; updating alone: Settings, Extensions |
| The room server (Supabase), for watching together | Encrypted messages: the name you type, what plays and where, chat. The key is made from the room code, so the server can't read them, and nothing is stored. What plays includes the extension's name and repository. Never video links | Only while in a room | Don't start or join one |
| The sync server (Supabase) | Your email, and your progress, library, watch stats, settings, searches and repositories | Only when signed in to sync | Sign out |

None of them get anything that identifies you, beyond your IP address, unless you sign in to sync.

## Build from source

Needs JDK 17 and the Android SDK.

```bash
./gradlew :desktopApp:run
```

```bash
./gradlew :androidApp:assembleRelease
```

```bash
./gradlew :appCore:jvmTest
```

More detail:
- [Mac and other desktops](desktopApp/MACOS.md): packaging, debugging, how extensions are converted.
- [Android, tablets and TV](androidApp/ANDROID.md): what differs from the desktop app, and what isn't done yet.
- [Sync backend](backend/supabase/README.md): setting up your own Supabase project.

GitHub Actions runs the tests and builds every platform, as downloadable artifacts, only when started by
hand: Actions > Desktop and Android builds > Run workflow. Pushes and pull requests don't start it. The jobs run on
[Blacksmith](https://www.blacksmith.sh) runners (the Intel Mac app on GitHub's own Intel runner), so the Blacksmith
GitHub App must be installed on the repository. Releases are
built on a Mac and published with `scripts/release.sh` (see `scripts/release.sh --help`), without
GitHub Actions: it makes the macOS apps and the Android APK, bumps the version, tags it and
publishes the release. Windows and Linux builds come from GitHub Actions only.

### Project layout

| Module | What it is |
| --- | --- |
| `appCore` | The shared app: Compose UI, player, extensions, library, downloads and sync. `jvmMain` is desktop, `androidMain` is Android. |
| `desktopApp` | The desktop entry point and installers. |
| `androidApp` | The Android and Android TV app (`com.hyperstream.app`). |
| `library` | CloudStream's extension API, shared with upstream. |
| `app` | CloudStream's original Android app, kept from upstream. |
| `backend/supabase` | The optional sync database and sign-in function. |

## Built on CloudStream

Hyper Stream wouldn't exist without [**CloudStream**](https://github.com/recloudstream/cloudstream)
and the [reCloudStream](https://github.com/recloudstream) team and contributors. This repository is
a fork of their work: the extension API in `library`, the extension format, the providers' code
and much of the app's logic are theirs, and the many extensions Hyper Stream plays from are written
by CloudStream's extension developers. Hyper Stream adds the cross-platform app on top.

Hyper Stream is an independent project, not made or endorsed by the CloudStream team. Please don't
report Hyper Stream problems to them; open an issue here instead.

If you find Hyper Stream useful, please support the original project too:
- ⭐ Star [CloudStream on GitHub](https://github.com/recloudstream/cloudstream).
- Contribute code, or help translate it on [Weblate](https://hosted.weblate.org/engage/cloudstream/).
- Write extensions, following the [extension developer guide](https://recloudstream.github.io/csdocs/devs/gettingstarted/).
- Read the [CloudStream documentation](https://recloudstream.github.io/csdocs/) and join their
  [Discord](https://discord.gg/5Hus6fM).

CloudStream's own Android app is at
[recloudstream/cloudstream](https://github.com/recloudstream/cloudstream/releases).

## Copyright and content

Hyper Stream, like CloudStream, hosts no media. **Please don't make illegal extensions, or use any
that host copyrighted media.** Extensions and repositories are made by third parties and aren't
checked or endorsed here. For CloudStream's stance on the DMCA and EUCD, see
[reCloudStream](https://github.com/recloudstream).

## License

Hyper Stream is free software under the [GNU General Public License v3.0](LICENSE), the same
license as CloudStream. You can use, change and share it under the same terms, and the git
history keeps the CloudStream contributors' authorship of their code.
