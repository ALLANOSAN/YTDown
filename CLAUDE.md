# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

YTDown — a native Android app (Kotlin + Jetpack Compose) that downloads YouTube audio/video, tags it,
and plays it back with a native BASS audio engine. The download/metadata logic lives in **Python**,
embedded in the APK via **Chaquopy** and called from Kotlin. There is no Flutter code left (only stale
Flutter entries in `.gitignore` / `local.properties`).

## Build & run

Everything Gradle lives under `android/`. The wrapper is at `android/gradlew`.

```bash
./build.sh                  # clean + assembleDebug
./build.sh debug install    # + adb install -r
./build.sh release          # assembleRelease (signed with the debug keystore)

cd android
./gradlew assembleDebug
./gradlew ktlintCheck ktlintFormat
```

Two files are required for the build to succeed and both are git-ignored:

- `.secrets.json` at repo root — parsed by regex in `android/app/build.gradle` for `FANARTTV_API_KEY`,
  exposed as `BuildConfig.FANARTTV_API_KEY` (`BuildConfigSecretsTest` fails without it). `build.sh`
  aborts if the file is missing.
- `android/app/google-services.json` — required by the Firebase/Crashlytics Gradle plugins.

`.secrets.json` may also carry `DISCOGS_CONSUMER_KEY` / `DISCOGS_CONSUMER_SECRET` (read the same way,
exposed in `BuildConfig`). Without them the Discogs fallback below is silently disabled.

Plugin versions are declared once in `android/build.gradle.kts` (the root build is Kotlin DSL; the
app module `android/app/build.gradle` is Groovy): AGP 9.3.1, Kotlin Compose plugin 2.3.21, KSP 2.3.11,
Hilt 2.60.1, Chaquopy 17.0.0. `kotlin.jvm.target=21` in `gradle.properties`.

Chaquopy invokes the host interpreter named `python3.14` (`buildPython "python3.14"`); it must be on
PATH. `abiFilters` are `arm64-v8a` and `x86_64` only, so `armeabi-v7a`/`x86` copies of `libbass.so`
in `jniLibs/` are never packaged.

Debug builds carry `applicationIdSuffix ".native"` — the installed package is
**`com.example.ytdown.native`**, not `com.example.ytdown`. The Activity class does *not* move with it:
it stays `com.example.ytdown.MainActivity`, so `am start` needs the absolute component
(`com.example.ytdown.native/com.example.ytdown.MainActivity`) — the relative `/.MainActivity` form
resolves to `com.example.ytdown.native.MainActivity`, which does not exist.

The ADB scripts in `scripts/test_automation/` already handle both sides:
`common.resolve_package()` prefers the installed `.native` variant and `common.start_app_activity()`
forces the absolute name. `test_common.py` (10 tests, pure `unittest`, no device needed) locks that
down — run it after touching `common.py`.

## Tests

**Python** — 211 tests across 21 files. No pytest config and no `tests/__init__.py`, so discovery
fails — run files individually from the python source dir:

```bash
cd android/app/src/main/python
PYTHONPATH=. python3 tests/test_runtime.py
PYTHONPATH=. python3 tests/test_metadata.py -k test_id3_injection
```

`tests/test_playlist_network.py` hits YouTube for real and self-skips unless `YTDOWN_NETWORK_TESTS=1`
is set. It exists to catch yt-dlp behaviour changes in `extract_flat`/`noplaylist` that mocks can't.

**Kotlin** — 421 tests across 79 files; JUnit4 + Mockito + Robolectric, under
`android/app/src/test/java/`:

```bash
cd android
./gradlew testDebugUnitTest
./gradlew testDebugUnitTest --tests '*MusicPlayerManagerTest*'
```

**On-device benchmarks** — `BenchmarkDeTagsTest` and `BenchmarkDeTagsSafTest` (androidTest) time
tag read/write on real library files: the current path (`processarViaSaf`: copy to cache, Mutagen, copy
back) against `read_file_metadata_fd` / `rewrite_file_metadata_fd` on the descriptor the
`ContentResolver` opened. They need a sample in `/data/local/tmp/ytbench/*.m4a` and must be run by hand:

```bash
./gradlew assembleDebug assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class com.example.ytdown.BenchmarkDeTagsSafTest \
  com.example.ytdown.native.test/androidx.test.runner.AndroidJUnitRunner
```

**Never `connectedAndroidTest`**: it uninstalls the app afterwards, wiping the user's database and SAF
grants. The SAF benchmark works in a hidden `.ytbench` folder with `.nomedia` inside the granted tree and
deletes it at the end; it fails unless the descriptor path is byte-identical to the current one. Measured
2026-12-07 on the device (MT6899, 40 files): read 40 → 7 ms, write 60 → 10 ms per file. Two traps it
found: reopening `/proc/self/fd/N` by path is `Permission denied` under scoped storage (pass the fd), and
a media file opened `"r"` goes through MediaProvider's location redaction (2-5× slower than `"rw"`).

In production, `TagsPeloDescritor` (`core/media/`) takes the descriptor path for SAF files and returns null
to fall back to the copy; `AcessoAoAudio.decidir(header)` allows it only for a clean m4a (mp3 → copy,
because Mutagen writing ID3 to an open file does not shrink the tag; m4a with a glued ID3 → copy, which
trims it). `TagsPeloDescritorTest` (androidTest, same manual `am instrument` run) proves on the device
that the result is byte-identical and nothing is left in the cache. Wired so far: `completarArtistaDoAlbum`,
which runs on every track the repair skips (~650 per pass); the full rewrite still copies.

**On-device smoke tests** — `python3 scripts/test_automation/run_tests.py` drives a connected device
over ADB (logcat assertions, not instrumentation). It does *not* download anything; it only checks app
state.

It gives 3/3 on a healthy app — verified on Android 16 (SDK 36) on 2026-09-01. It used to give 1/3
on a healthy app; the four checks that lied were fixed the same day, and the shape of those bugs is
worth knowing before writing a new check:

- **`dumpsys window windows` no longer prints `mCurrentFocus` on Android 16.** Plain `dumpsys window`
  does. Use `common.get_focused_package()`.
- **logcat truncates the process name to 15 chars**, so `com.example.ytdown.native` appears as
  `e.ytdown.native` and grepping the full package never matches. Filter by PID:
  `common.get_app_logcat()`.
- **`adb pull` prints "1 file pulled"**, not the file. A check asserting on that output was asserting
  on the pull message. Read the file on the device: `common.dump_ui_hierarchy()`.
- **A device preference is not an app health signal.** `lock_screen_show_media` returns `null` when
  untouched and used to fail the whole suite. `common.resumir_checks(obrigatorios, informativos)`
  decides the exit code from required checks only and prints the rest as `INFO`.

Those four helpers live in `common.py` and are covered by `test_common.py` — 23 pure `unittest` tests
that mock `run_adb` and need no device. Run it after touching `common.py`.

A red result still deserves `adb logcat -b crash`: an empty crash buffer plus a focused
`MainActivity` means the app is fine and the script is not.

## Architecture

### Kotlin ↔ Python bridge

Python is the source of truth for downloading and tag *writing*. `android/app/src/main/python/ytdown.py`
is the only facade Kotlin should call; it re-exports from `download.py`, `fetch.py`, `metadata.py`
and `runtime.py`.

Metadata *lookup* is Kotlin-side, not Python: `MusicBrainzService` → `CoverArtArchiveService` /
`LastfmService` → `FanArtTvService`, orchestrated by `MediaImportProcessor` (package
`com.example.ytdown.core.media`, but the file sits at `ui/screens/MediaImportProcessor.kt` — see
*Package vs. directory* below), which then calls Python (Mutagen) to write the tags. The old
`enrich.py::search_metadata` path was removed — it only returned title/artist/album, with no track
number, year, or cover-art IDs.

`LastfmService` no longer calls Last.fm: the API started demanding a paid Pro subscription (HTTP 403 on
every call), so it was removed on 2026-12-21 along with `LASTFM_API_KEY`. The class keeps its name but
only queries iTunes and Deezer (album/track cover, artist photo); `MetadataService` gets the artist photo
from Deezer too. Both only accept results from the same artist — textual search returns look-alikes.
TheAudioDB (free key `123`, 30 req/min, exact album name only) is the last cover/photo source.

- Callers: `core/business/YtDlpWrapper.kt`, `PythonBridge.kt`, `core/artwork/PythonMetadataBridge.kt`
  (`Python.getInstance().getModule("ytdown")`).
- **Every public Python function returns a `json.dumps(...)` string.** Kotlin parses it with `JSONObject`.
  Failures come back as `_failure_payload()` shapes: `{success, error, stage, retryable, ...}`.
- Adding a Python entry point means adding it to both the module and `ytdown.py`'s `__all__`.

`runtime.py` can download a newer yt-dlp wheel at runtime into `filesDir/runtime_packages/yt_dlp/`
(SHA256-verified, zip-slip guarded) and reload it over the pip-bundled copy — so the yt-dlp version at
runtime is not necessarily the one Chaquopy installed at build time.

After installing a new wheel, `runtime._descarregar_yt_dlp()` drops `yt_dlp` **and every `yt_dlp.*`
submodule** from `sys.modules`. Dropping only `yt_dlp` kept the old `yt_dlp.version` and extractors
loaded: the app kept reading and running the old version and said "already up to date" in a loop.

Never force `extractor_args.youtube.player_client` (`fetch.py`, `availability.py`). Forcing
`["android", "web"]` broke every search with "Requested format is not available" — YouTube stopped serving
audio to those clients without a PO token. yt-dlp's default client choice works even without a JS runtime
(the device has none) and is retuned every release. `tests/test_clientes_do_youtube.py` guards it; its network
case runs with `YTDOWN_NETWORK_TESTS=1`.

FFmpeg ships as `jniLibs/arm64-v8a/libffmpeg_exe.so`; `download.py::_resolve_ffmpeg_binary()` resolves
it from the native lib dir because Android 10+ refuses to exec anything outside it. Keep the `lib*.so`
naming for any new bundled executable.

### Download pipeline

`DownloadViewModel` → `DownloadScheduler` (enqueues a unique `OneTimeWorkRequest`) → `DownloadWorker`
(foreground, drains `repository.nextPending()` in a loop) → `DownloadEngine`/`YtDlpWrapper` → Python →
`DownloadMetadataManager` writes tags and rescans media. Progress and status are persisted to Room,
never held only in memory, so the queue survives process death.

The download does **not** look up album/year/cover: that took 10-42 s per track and held the queue.
After exporting, `DownloadWorker` enqueues `EnriquecimentoWorker` (a `ManutencaoWorker` on the shared
maintenance queue) with a `PedidoDeEnriquecimento`; it runs `MediaImportProcessor.process` on the
exported `content://`. Audio format: `download.py::_formato_de_audio` asks for the ready-made m4a (140)
or opus, so `FFmpegExtractAudio` copies instead of re-encoding (~4.5 s → ~0.2 s per track).

Parallel, like SnapTube (its code, read 2026-12-24: 2 tasks by default, Wi-Fi and mobile data apart,
1-10, and 4 connections per file): `DownloadWorker` drains the queue through `ExecutorDeFila` with
`PreferenciasDeDownload.simultaneos(emWifi)` slots (Settings → "Downloads"), reserving each item as
`downloading` before it takes a slot; each item gets its own `cache/downloads/<id>` dir and its own
notification (the foreground one is the group summary). In Python, `_extrair_e_baixar` extracts with
`download=False`, `_baixar_em_partes` fetches plain http(s) formats in `partes` Range requests, then
`process_ie_result` finds the file and only post-processes — `_corrigir_m4a_dash` runs yt-dlp's
`FFmpegFixupM4aPP` itself, since yt-dlp skips it for an existing file (left a DASH-fragmented m4a).
Any failure falls back to yt-dlp's own download.

Range requests are capped at `downloader_options.http_chunk_size` (10 MiB): googlevideo throttles bigger
ones to ~34 KB/s (a 25 MB part never finished). When the player carries an ad, formats get `available_at`
and googlevideo answers 403 until then; `_baixar_em_partes` sleeps for it, like yt-dlp's downloader.

**Fast path** (`innertube.py`, `download.py::_baixar_pelo_caminho_rapido`): for audio, one POST to
`youtubei/v1/player` (~0.2 s) instead of yt-dlp's ~3 s extraction (webpage, player JS, JS challenge). Clients,
versions and user agents are read from the loaded yt-dlp's `INNERTUBE_CLIENTS`, so a runtime yt-dlp update also
refreshes this path; clients needing the JS player or auth are skipped. On 2026-12-24 `ios_producer` gave itag
140 with a direct URL and no PO token (0.8 s per track end to end vs 8.3 s via yt-dlp); it has no opus, so opus
always goes through yt-dlp. Artist/album/year for "Topic" tracks come from `shortDescription` with yt-dlp's own
regex. Any refusal falls back to yt-dlp.

**PO token** (`core/youtube/`): `PoTokenPelaWebView` runs BotGuard in a hidden, network-blocked WebView
(`MinterDoBotGuard`) and mints `CredencialDoYouTube` (GVS token over visitorData, player token over videoId),
passed to Python as `credencial_json`. It is a *web* token: only clients in yt-dlp's `WEBPO_CLIENTS` get it.
15 s budget per call (mutex wait excluded), 5 min pause after a failure. Not yet proven on the device —
`PoTokenNoAparelhoTest` (androidTest, manual `am instrument`) is what checks that YouTube accepts it.

**Android integrity token** (`core/youtube/IntegridadeAndroid.kt`): port of SnapTube's `o.C1836Ic`
(`assets/youtube/getpo_precoded` POSTed to `getPoIntegrityToken`, `PotDescriptor` encrypted with AES-GCM and
wrapped in a base64url `Container`). Today that endpoint answers HTTP 200 with an empty body even for the
SnapTube asset (checked from the device with the same `HttpURLConnection`); SnapTube accepts it because Wire
decodes missing `desc`/`backup` as empty `ByteString`s, not null, and still builds the container — `lerResposta`
does the same, rejecting only malformed protobuf. Cached per visitorData by `GeradorDeIntegridadeAndroid` (TTL `time - 30 min`,
floor 5 min, 5 min pause after a failure). `MontadorPelaWebView` attaches it as `po_token_android` outside the
WebPO 15 s budget (own 8 s cap) and a failure there never drops the WebPO session. It is *not* WebPO: only app
clients (`android`, `android_vr`, `ios`) use it as player token, and `innertube.py` sends WebPO tokens only to
yt-dlp's `WEBPO_CLIENTS`. The same file detects localized bot-check reasons (`_MENSAGENS_DE_BOT_CHECK`) plus the
`LOGIN_REQUIRED`/`errorScreen` heuristic for `CLIENTES_QUE_DETECTAM_BOT`, and remembers the winning client per
(video, codec) in `CACHE_DE_CLIENTES` (LRU 50, wired in `_baixar_pelo_caminho_rapido`).

**JS challenges on the WebView** (`motor_js.py`, `core/youtube/MotorJsDaWebView.kt`): yt-dlp's n/sig challenges
run in a hidden, network-blocked WebView (V8 with JIT) instead of the bundled QuickJS (`libqjs_exe.so`, an
interpreter). `motor_js` registers a subclass of the loaded yt-dlp's `EJSBaseJCP` with preference 1100 (deno is
1000, quickjs 850) that hands the exact QuickJS script to `MotorJsDaWebView.avaliar` (delivered once by
`YtDlpWrapper` through `definir_motor_js`). It is only available in a `YoutubeDL` whose `extractor_args` carry
`youtubejsc-webview: ligado=sim` (download only): any JS runtime switches yt-dlp's default clients from
`visionos` to `tv_samsung`+`visionos` and makes fetch/availability load the player. Error or 20 s timeout → 5 min
pause and yt-dlp falls back to QuickJS. Re-registered after a runtime yt-dlp reload (the registry is global per
loaded package). Desktop, same 3.5 MB script: node 1.1 s vs qjs 10.3 s. `MotorJsNoAparelhoTest` (androidTest,
manual) measures it on the device. `download._clientes_de_navegador` adds `mweb` (uses the WebView PO token) to
the default clients — off by default, see the CLAUDE.md rule on `player_client`.

The bot-check ("Sign in to confirm you're not a bot") seen on 2026-12-24 was the home IP being flagged,
not yt-dlp: the same yt-dlp passed over the desktop's IPv6 and failed over the shared IPv4. SnapTube got
through the same IP thanks to a BotGuard PO token generated in a hidden WebView.

Never pick the tag writer from a path: `metadata.py` chooses by extension and a MediaStore URI has none.
`CopiaParaRegravar` / `CabecalhoDeAudio` decide from the content — guessing "mp3" glued ID3 onto m4a
files twice (19 files, then 10).

The manifest removes `WorkManagerInitializer` from `androidx.startup` — `YTDownApplication` implements
`Configuration.Provider` with `HiltWorkerFactory`. A new worker must be `@HiltWorker`.

**Playlists expand exactly once, in `fetch_video_info`.** `download_video` writes to a single fixed
`output_path` with no per-track placeholder, so if yt-dlp re-expands the playlist there the N tracks
all land on the *same* file and silently overwrite each other. Hence `noplaylist: True` in
`download.py` (non-negotiable) and an explicit refusal of bare `/playlist?list=X` URLs, which ignore
that flag. `fetch.py` uses `extract_flat: "in_playlist"` — not `True`, which returns
`{_type: "url", title: None}` and collapses a shared album link into one "Sem título" item. Mix/radio
(`list=RD...`) never expands: YouTube generates those entries indefinitely.

### Artwork and tag repair

The two buttons in `SettingsScreen.kt` ("Reparar Tags" → `repairAllMetadata()`, "Capas" →
`enrichAllArtwork()`) run over the whole library, so they are the easiest place to corrupt every file
at once. Two rules hold the design:

- `ArtworkEnricher` and `MetadataRepairer` depend on **ports**, not concrete services —
  `RecordingLookup`, `CoverSource`, `TagWriter`, `BibliotecaDeAudio`, `TagRewriter`
  (`core/business/ArtworkPorts.kt`, bound in `di/ArtworkModule.kt`). The point is testability:
  `PythonMetadataBridge` calls `Python.getInstance()` and cannot run in a unit test, which used to
  make the entire scan unverifiable.
- The *decisions* live in pure objects with no I/O: `ArtworkPolicy`, `ReparoDeCapaPolicy`
  (`core/artwork/`) and `ReparoDeTagsPolicy` (`core/business/`). `AcaoDeReparo.SEM_FONTE` exists
  because MusicBrainz silence under rate limit is not evidence — acting on it rewrote covers from
  stale album names.

All four library-wide buttons (Reparar Tags, Capas, Recuperar, Renomear) only **enqueue**: each is a
`@HiltWorker` subclass of `ManutencaoWorker` (`core/infrastructure/work/`) running as a `dataSync`
foreground service with a progress notification, so it survives the app being closed — in
`viewModelScope` they died when Android reclaimed the backgrounded process. They share **one unique work
queue** (`ManutencaoWorker.FILA`, `APPEND_OR_REPLACE`) so two never touch the same files at once; the
screen follows that queue through the pure `AcompanhamentoDaManutencao`. Verified on the device: after
Home + `am kill` the process stayed up and the repair kept advancing.

Network: `ManutencaoWorker.enfileirar(..., precisaDeRede)` adds `NetworkType.CONNECTED` (all but Renomear),
so WorkManager stops the task when the network drops and restarts it when it returns. The repair also
asks `Conectividade` before each track and pauses at once offline. Tracks already checked live in
`MemoriaDoReparo` (SharedPreferences), so a restart — process death, reinstall, reboot — resumes instead
of starting over. A pause with `pendentes > 0` (MusicBrainz down) returns `Result.retry()` with
exponential backoff, up to `DecisaoDaManutencao.MAX_TENTATIVAS`. Verified on the device: Wi-Fi off stopped
the repair at once; Wi-Fi on resumed it 8 s later without a tap.

Recording lookup goes through `BuscadorDeGravacao`: MusicBrainz first, **Discogs only when MusicBrainz
answers `NaoEncontrada`** (`DiscogsService` + the pure `SeletorDoDiscogs`). `SemResposta` is never masked
by Discogs — the repair's `DisjuntorDoMusicBrainz` must still see the outage. Discogs gives album and year
but no track number or cover IDs, and does not flag live albums (filtered by title). It was chosen after a
live probe: 9/10 right on the library's problem tracks, including ones MusicBrainz lacks.

`MusicBrainzService.pickOriginalRecording` picks the oldest non-compilation release, not
`recordings[0].releases[0]`; the latter wrote greatest-hits albums and their covers into the library.
File duration separates *versions* (live, re-recording), not releases of one recording: when only
compilations/singles fall inside the tolerance, it takes the original album with the closest length
("Is There Anybody There": 238 s video vs 247 s Lovedrive reissue). `SeletorDoDiscogs` ignores a leading
"The" only when no exact-name artist is present — "The Scorpions" (1965) is another band.
`parseSearchResponse` distinguishes a throttled response (`{"error": ...}`, sometimes with HTTP 200)
from a genuine miss, and `searchRecording` retries with backoff instead of reporting "not found".

Titles: `cleanFilenameTitle` strips video-only groups ("(HQ)", "(Official Video)"); `tituloSemPrefixos`
also strips other names of the band (`NomesDoArtista` → Discogs `namevariations`, "Rez Band").

Deleting a track (long-press menu → Excluir) goes through `ExclusaoDeMusica`: file first
(`DocumentsContract.deleteDocument` for SAF, MediaStore delete, or `File.delete`), DB row only after.

### Playback (BASS, not ExoPlayer)

- `BassCore` — singleton over `com.un4seen.bass.BASS` (JNI, `java/com/un4seen/bass/BASS.java` +
  `jniLibs/*/libbass.so`), initialized in `YTDownApplication.onCreate()`.
- `BassPlaybackEngine` / `BassFXEngine` — playback and the equalizer DSP.
- `BassMediaSessionAdapter` — a Media3 `SimpleBasePlayer` that fronts the BASS engine so
  `MediaPlaybackService` (a `MediaSessionService`) can expose a real `MediaSession` for the
  notification, lock screen, Bluetooth buttons and the Android 16 Now Bar.
- `PlaybackController` — the app-side `MediaController` client; `PlaybackUiState` is the single source
  of truth for UI.

Bluetooth A2DP can suspend the audio device during long pauses, which makes BASS fail with
`BASS_ERROR_START`. `BassCore.isDeviceRelatedError()` / `reinitialize()` exist for that; keep the resume
and stream-recreation order in `BassPlaybackEngine` when touching it (there is no separate doc for it).

### Persistence

One Room database: `AppDatabase` (`ytdown.db`) — downloads and library; explicit `ALL_MIGRATIONS`
plus `fallbackToDestructiveMigration()`. Schemas are exported to `app/schemas` and bundled into debug
assets.

The library reads the `downloads` table. There used to be a `songs` table (`SongDao`) that was only
ever written to; it was dropped in schema v5 (`MIGRATION_4_5`). `SongEntity` survives as a plain
data class: the enrichment result that `LibrarySync.merge` copies onto the download row.

(There used to be a second, `MetalDatabase`, for a metal-discovery feature. That whole feature —
screens, ViewModels, repositories, the Paging 3 `RemoteMediator` and `metal_archives.py` — was removed
on 2026-09-01 after its tab and route were deleted. Don't reintroduce references to it.)

### UI layering

Compose + Hilt. `MainActivity` → `RootApp` → `MainNavigation` (routes in `ui/navigation/Screen.kt`).
ViewModels in `ui/` own `StateFlow` state; `providers/` keeps only `BrowserProvider` (its lowercase
`browserProvider` accessor is what `BrowserScreen` uses), `DownloadDiagnosticsProvider` and the pure
`EnderecoDoNavegador`. The other providers and `PlayerViewModel` were dead code, removed 2026-12-22. `services/` is a flat bag
of app services (storage, scanning, MusicBrainz, iTunes/Deezer covers, artwork, observability).

The **Navegador** tab's `WebView` lives in `NavegadorRetido` (`ui/screens/`), remembered in
`MainNavigation` for the Activity's lifetime. `BrowserScreen` borrows it (`emprestar`) and gives it back
(`guardar`, which also pauses page media so a YouTube video can't play over the BASS player). Creating the
`WebView` inside the screen destroyed the page and its back history on every tab switch.
`NavegadorRetidoTest` (androidTest, manual `am instrument`) covers it. Two layout facts from the device: the
page needs the full width — at 343 CSS px YouTube's 360 px side drawer peeks out as a gray strip — and the
address field must hand focus to the `WebView` after Go, because with a hardware key the window leaves
touch mode and a plain `clearFocus()` sends focus straight back to the field.

Errors go through `ObservabilityService.trackError(tag, message, throwable, extras)` (Crashlytics +
logcat), not bare `Log.e`.

## Conventions

- Comments, KDoc, log strings and commit messages are in **Portuguese**; keep matching the surrounding file.
- Conventional-commit prefixes (`feat:`, `fix:`, `refactor:`), lowercase, no accents in the subject line.
- Domain primitives are `@JvmInline value class`es in `core/domain/BinaryTypes.kt` (`VideoUrl`,
  `FilePath`, `ExitCode`) — pass those, not raw `String`.
- The stack is AGP 9.3.1 + KSP 2.3.11 + Hilt 2.60.1, all pinned in `android/build.gradle.kts`. There
  is no `resolutionStrategy`/`force` block and no `ksp.useKSP2` flag any more — KSP2 is on by
  default. `gradle.properties` still carries a comment about the old KSP2 workaround; it documents a
  setting that no longer exists.
- `.gitignore` excludes `*.so`, `build.sh`, `.planning/`, `.agent/` and most of `scripts/` — several
  tracked-looking files are local-only. The exception is `scripts/test_automation/`, re-included via
  `/scripts/*` + `!/scripts/test_automation/` (the negation only works because the parent pattern
  ends in `/*`, not `/`).

### Package vs. directory

Four files declare a package that does not match the directory they live in. Kotlin allows it, but
`find`/`Read` on the package path fails and greps for the "expected" location come back empty:

| File on disk | Declared package |
|---|---|
| `ui/screens/MediaImportProcessor.kt` | `core.media` |
| `ui/screens/MetadataExtractor.kt` | `core.metadata` |
| `ui/screens/SongEntity.kt` | `core.domain` |
| `core/business/MusicBrainzRecording.kt` | `core.metadata.model` |

Locate these by class name, not by path.

## Stale docs

`.planning/codebase/*.md` and `.agent/ARCHITECTURE.md` are git-ignored local snapshots from 2026-05-09
that **contradict the current code** — TESTING.md claims no tests exist (there are 632: 421 Kotlin +
211 Python). Do not trust them; this file is the source of truth. `implementation_plan.md` (proposing
a drop of Chaquopy for `youtubedl-android` + `jaudiotagger`, a migration that never started) was
deleted for the same reason.

## Errors and logging

`LocalLogger` is the single funnel: `LocalLogger.error(msg, throwable, tag)` writes to logcat **and**
Crashlytics, after redacting URLs (which carry `api_key`) and device paths via `LocalLogger.sanitize`.
It is an `object`, so it needs no DI — do not call `android.util.Log.e` directly. `ObservabilityService.
trackError` delegates to it and only adds Crashlytics custom keys. Flow tracing belongs in
`LocalLogger.debug`, not in `error`, or it floods the crash reports.
