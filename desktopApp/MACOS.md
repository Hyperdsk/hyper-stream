# Hyper Stream for macOS

Hyper Stream is a native app built on CloudStream's open-source library and extension format.

It is made with Compose Multiplatform on top of the
cross-platform `library` module. It loads the same extensions as the Android app.

## Requirements

- JDK 17 or newer
- The Android SDK, only because the Gradle build also configures the Android targets

## Run and build

```bash
./gradlew :desktopApp:run
```

```bash
./gradlew :desktopApp:createDistributable   # HyperStream.app in desktopApp/build/compose/binaries/main/app
./gradlew :desktopApp:packageDmg            # installer .dmg
```

```bash
./gradlew :appCore:jvmTest
```

To check how many of a folder's extensions load, point the compatibility sweep at it:

```bash
CS_COMPAT_DIR="$HOME/Library/Application Support/HyperStream/Extensions" ./gradlew :appCore:jvmTest --tests '*Compatibility*'
```

To debug, start with a debugger listening on `127.0.0.1:5005`, then attach from IntelliJ with a Remote JVM Debug configuration:

```bash
./gradlew :desktopApp:run -PdebugApp
```

`run` loads classes from the build folder, so rebuilding or running tests while it is open can crash it with `ClassNotFoundException`. To keep a session safe while you work, run a packaged copy instead (with `-PdebugApp` it includes the debugger agent):

```bash
./gradlew :desktopApp:createDistributable -PdebugApp && ./desktopApp/build/compose/binaries/main/app/HyperStream.app/Contents/MacOS/HyperStream
```

App data lives in `~/Library/Application Support/HyperStream`.
Start with `-Dcloudstream.dataDir=/some/folder` to use another folder.

## App icon

The icon is the Hyper Stream HS monogram. Sources and how to make the icon files are in `branding/README.md`.

## How it works

The screens, extension management, storage and downloads are shared with the Android phone and TV app (see `androidApp/ANDROID.md`). They live in `appCore/src/jvmCommonMain`. Mac-only parts (the mpv player, the stream proxy, dex2jar and the Android stand-ins) are in `appCore/src/jvmMain`, and `desktopApp` only has the window and menu bar. Paths below are under `com/lagradost/` in those folders.

| Area | Where | Notes |
| --- | --- | --- |
| Extensions | `desktop/plugins/PluginLoader.kt` | Unzips a `.cs3`, converts `classes.dex` to a JVM jar with dex2jar, loads it in its own class loader. |
| Android stand-ins | `android/`, `androidx/`, `cloudstream3/plugins/Plugin.kt` | Same class names and signatures as Android, so extensions link without recompiling. `getSharedPreferences` is file-backed. |
| Repositories | `desktop/plugins/ExtensionManager.kt` | Same `repo.json` and `plugins.json` formats, links, `cloudstreamrepo://` and short codes as Android. A link to a list of repositories, such as the community `repos-db.json`, adds every repository in it. |
| Repository API for extensions | `cloudstream3/plugins/RepositoryManager.kt` | Same names and signatures as Android, so extensions that add repositories themselves, such as MegaRepo's MegaProvider, work. |
| Android placeholders | `desktop/plugins/AndroidStubs.kt` | Generates do-nothing versions of the Android classes an extension mentions (settings screens, toasts) and redirects calls to members the desktop stand-ins lack. App class relationships come from the Android sources at build time (`generateAppClassIndex`). |
| Translation fixes | `desktop/plugins/InnerClassFixer.kt` | Undoes a wrong guess dex2jar makes about local classes in shrunk extensions, which otherwise breaks Kotlin reflection and JSON parsing. |
| Player | `desktop/player/MpvPlayer.kt`, `LibMpv.kt` | libmpv, called through JNA, draws frames into memory for Compose. Tracks, subtitles, speed, resume. Its library comes from our `player-libs` release (`gradle/player-libs.properties`), downloaded by `:appCore:fetchPlayerLibs` and built by `scripts/player-libs/build.sh`. |
| Stream proxy | `desktop/player/StreamProxy.kt` | Loopback-only HTTP proxy that adds each link's headers and rewrites HLS playlists, keeps what was streamed for going back, and decrypts ClearKey streams. |
| Screens | `desktop/ui/` | Home, Search, Details, Player, Library, Extensions, Settings. One immutable state per screen, as `COMPOSE.md` asks. |
| Downloads | `desktop/download/DownloadManager.kt`, `HlsPackage.kt` | Direct files resume with Range requests. HLS uses the library's `M3u8Helper2` like Android, including AES-128. Streams with audio in a separate playlist save both tracks plus local playlists. Saved to `~/Movies/HyperStream` by default (`~/Videos/HyperStream` on Windows and Linux), with subtitles alongside. Downloaded episodes play offline. |
| Parallel streaming | `desktop/player/ParallelStream.kt`, `StreamProxy.kt` | Direct video files are fetched ahead in 2 MB chunks over up to 16 connections, and HLS segments are prefetched in parallel. Set under Player, Streaming connections. |
| Skip intros | `desktop/player/SkipStamps.kt` | Same free sources as Android: AniSkip, TheIntroDB, IntroDB. Skip button, optional auto-skip, S key, and the fixed 85-second "Skip opening" button. |
| Sync | `desktop/sync/` | Optional, under Settings, Sync: watch progress, library, settings, remembered sources, repositories and extensions sync across the Mac, phone and TV through Supabase. Sign in with an emailed code or link. See `backend/supabase/README.md`. |
| Updates | `desktop/update/UpdateChecker.kt` | Settings → Updates checks GitHub, picks the macOS build for this Mac's architecture, downloads it and opens the `.dmg`. Windows and Linux open the `.msi`/`.deb` the same way. |
| Demo provider | `desktop/plugins/DemoProvider.kt` | Off by default. Open movies from public test streams, for trying the app without extensions. |

## Not done yet

- Chromecast, account sync (AniList, MAL, Simkl) and subtitle search.
- DASH streams can't be downloaded, as on Android. HLS streams with separate audio tracks download as a folder of local playlists (`Title.hls/master.m3u8`), which mpv and ExoPlayer play offline.
- Extensions that need a WebView (Cloudflare checks) fail, because `WebViewResolver` has no JVM implementation upstream.
- Extension settings screens are Android UI and stay off. The Extensions screen says so for each affected extension.
- Torrent links are skipped.

## Upstreaming

The CloudStream maintainers have said they won't accept AI-written code for the Compose
rewrite. Treat this as a fork, under the project's GPL-3.0 license.
