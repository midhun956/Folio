# Folio online discovery

## Entry points

Open the compass in the Library header. The sliders in Discover and **Settings → Discover** control access, search order, personal catalogs and history. Opening Settings alone does not fetch catalogs. Search suggestions use the selected catalog or the first enabled supported search API after 375 ms. Use a two-letter language code such as `en` or `fr`. An EPUB or PDF filter restricts results to records with a matching direct acquisition.

**Read now** queues a download and opens the native reader if the download screen is still active on completion. Leaving the screen keeps the transfer in the background. Use Library or Downloads to open it later. **Add to reading queue** adds an existing imported book if available, otherwise it saves a title and author for later. Preview and borrowing links open the provider in the system browser.

## Architecture and storage

The working tree was compared with KNITIPKA/frog-reader at `9666612`. The library at this revision uses Room 3 and SQLite. Some older architecture notes describe JSON files. The library remains the only owner of book files, personal records, progress, backups and reading statistics.

OpenlibExtended `v1.9.0` at `6cc108b` was a design reference. Its source flags exclude Anna’s Archive. Its search manager routes by preference and falls back sequentially. Its instance manager and catalogue cache service locations, and its download manager publishes task state separately from its library. Folio uses independent Kotlin implementations, documented API and feed links, and user-configured servers. No Dart or AGPL code, browser challenge handling, mirror scraping or remote service registry was imported.

| Path under app/src/main | Responsibility |
| --- | --- |
| java/com/example/frogreader/data/online/Models.kt | Normalized records, acquisitions, query, cursor, preferences |
| data/online/network | OkHttp, HTTPS redirect checks, limits, cancellation, failure categories |
| data/online/providers | API-specific request parameters, response mapping and acquisition policy |
| data/online/repository | Selection, deadlines, fallback, per-source cache and duplicate suppression |
| data/online/download | WorkManager queue, range transfer, integrity checks, notifications and staged import |
| data/SettingsRepository.kt | Separate Discover keys in the existing Preferences DataStore |
| data/parser/BookParsers.kt | Recognizes safe OPF candidates so the existing engine can try package recovery |
| FrogReaderApp.kt, MainActivity.kt, ui/nav, ui/library, ui/settings | Lazy services, navigation, library shortcut and settings entry |
| ui/discover | Lifecycle-aware StateFlow view model, Material search, catalog, queue and detail screens |
| AndroidManifest.xml, assets/licenses | Network and notification permissions, dependency attribution |

Java and Kotlin paths after the first row are relative to the same package. The Gradle catalog and app module add OkHttp and test-only MockWebServer. No reader layout, Rust, database schema or backup format change is required.

## Request lifecycle

1. Discover initializes the shared HTTP client on an IO dispatcher. The library startup path makes no Discover requests. Opening Discover requests popular Gutendex titles and daily Open Library works only when enabled.
2. A search cancels its predecessor. Source capability checks precede a 12-second per-source deadline. Empty results and independent failures allow fallback. Manual selection and pagination stay with a single source. The query cache holds 12 pages for five minutes. The HTTP cache is limited to 24 MiB. The English Wikisource feed has a 15-minute session cache.
3. Only links classified by a source as direct EPUB or PDF acquisitions can enter the queue. The app stores a maximum of 32 pending tasks, plus recent completions. WorkManager input contains a random ID and attempt generation. Queue metadata and partial files live under the app-private no-backup directory. Network constraints let Android schedule work without background polling. One transfer runs at a time. Android can defer or interrupt regular workers, particularly on battery saver or very slow networks.
4. Downloads stream into UUID-named part files. A resumed request sends a strong ETag with If-Range. Appending requires an exact 206 range, matching validator and consistent size. A full 200 truncates the partial. A 416 or inconsistent range triggers one unconditional fresh request. Recoverable network errors have bounded automatic retries. Pause retains bytes. Cancel removes them. Servers without a strong validator restart from zero.
5. The 512 MiB download cap, response checks, trusted SHA-256 when provided, ZIP directory and streamed CRC verification protect the import boundary. Archive paths, ratios, expanded byte count and entry counts use existing reader limits. Known EPUB DRM markers are rejected. No package XML is rewritten. Native OPF recovery still decides whether the package is readable. PDFs must open in the app’s isolated PDF service before commit.
6. The existing repository stages the file. An identical stored book is reused. A different edition is kept separately. A successful commit or verified duplicate produces a library ID before completion. Failed validation never replaces a local book. Opening the result uses ReaderRoute and the existing offline reader.

## Privacy and constraints

No account, application server, analytics or ad SDK is required. Enabled third parties receive search terms, IP addresses and requests for visible covers. Automatic fallback may send the same query to more than one catalog. Manual source selection limits search routing. Personal catalog addresses, including any access tokens in the URL, are stored in app preferences. Android settings backup rules may include those preferences. Use a revocable read-only URL from a trusted server. The optional Google Books key is held in memory only. Clearing history removes saved searches and recent records. Already imported books remain in Library.

The Discover switch controls catalog traffic and transfers. Existing app update functionality is separate. Data already downloaded is usable offline. A source may remove a title, restrict it by region or change a file. A successful import cannot guarantee that every page will render or that every form of DRM is detectable. The app does not remove DRM. The original problem EPUB was unavailable, so the regression fixture specifically tests the missing-container case.

## Build and verification

Use JDK 21, Android SDK 37, CMake 3.22.1, NDK 30.0.16248370, the pinned rust-toolchain.toml and cargo-ndk 4.1.2. Set ANDROID_HOME and JAVA_HOME. Run from the project root.

```sh
cargo install cargo-ndk --version 4.1.2 --locked
./gradlew -PabiFilter=arm64-v8a :app:assembleDebug
./gradlew -PabiFilter=arm64-v8a :app:testDebugUnitTest
```

Omit the ABI filter for the standard four-ABI build. Debug uses the existing debug application ID suffix. A release update needs the same signing key as the installed app.

Local JVM tests use MockWebServer, ZIP fixtures, the host Rust library and the existing repository test setup. To opt into real HTTPS smoke tests, set FOLIO_LIVE=1 and run the LiveCatalogTest class with Gradle. That test contacts third parties and downloads a public-domain EPUB. Normal test runs skip it.

Device checks should cover denial of notification permission, airplane mode, process death during a range transfer, pausing before verification, background completion, opening and reopening both formats, and verifying library scrolling and page turns at 120 Hz.
