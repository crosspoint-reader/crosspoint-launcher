# CrossPoint for Android

A free, open-source launcher for Android E Ink readers with a lightweight built-in EPUB reader, OPDS catalog browser, and optional CrossPoint Sync account. Requires Android 10 or newer.

**[Download the APK and installation instructions: android.crosspointreader.com](https://android.crosspointreader.com)**

This is the Android app. The CrossPoint firmware for the Xteink X3 and X4 is at [crosspoint-reader/crosspoint-reader](https://github.com/crosspoint-reader/crosspoint-reader), and CrossPoint Sync is the companion app for phones.

The welcome screen offers **Log in**, **Sign up**, and **Skip for now**. The same account screen and reading stats are available in **Settings → CrossPoint Sync**. Use a sync username/password (the same credentials as a reader), not a website master token. The default server is `https://sync.crosspointreader.com`; self-hosted HTTPS servers are supported.

When connected, the built-in reader pulls the latest reading position on open/resume and saves the visible text location locally every 30 seconds and uploads it every five minutes and when paused. Its **Sync** button also runs this exchange. Newer remote locations restore automatically unless reading has already moved, in which case the reader offers a choice. Opening a book never uploads a stale local location over a newer remote one. Offline changes are journaled and retried, and missing covers are looked up automatically. Read books and books needing covers are added to the synced library. Covers remain available offline after disconnecting. Stats use the server’s account overview for totals and streaks, including its CrossPaper counting preference. The timeline includes history-only books. Self-hosted servers without the overview route use the earlier activity and summary data. Print-page counts and progress percentages are estimates. Older queued positions do not overwrite a newer server position. No new server routes or deployment are required.

The integration uses `/users/create`, `/users/auth`, `/api/v1/documents`, `/api/v1/progress`, `/api/v1/stats/activity`, `/api/v1/stats/summary`, `/api/v1/stats/overview`, and optional per-book clipping sync. Library lookups follow document and progress cursors. Offline progress carries its original reading time, EPUB language, and connector IDs from a CrossPoint book sidecar when available. Manual sync also uses `/api/v1/bookmarks/:id` and `/api/v1/stats/sessions` on compatible servers. Sync credentials are stored in app-private, non-backed-up storage.

Servers behind an access proxy such as Cloudflare Access can be reached with up to two custom request headers (for example `CF-Access-Client-Id` and `CF-Access-Client-Secret` from a service token). Set them under **Change server** before logging in, or **Headers** once connected. They are sent only to the sync server's own origin, never to metadata or cover hosts elsewhere.

Missing covers and book metadata come from metadata.dev by ISBN or title and author. Existing covers take precedence. For Kindle books, a linked Kindle connector supplies the title for an ASIN through `/api/v1/connectors/kindle/lookup`. Public metadata and cover requests carry no sync credentials or API key. [Metadata API](https://metadata.dev/docs)

### Built-in EPUB reader

- **Text and layout.** Open **Font** to adjust font family and size, line spacing, word and character spacing, margins, paragraph alignment and indentation, hyphenation, or Focus Reading. The reader supports installed fonts, paged reading, and continuous scrolling.
- **Book formatting.** The reader displays illustrations and tables. With **Book's Embedded Style** enabled, it applies supported publisher CSS, including drop caps, small caps, shaded boxes, and explicit page breaks. The **Images** setting offers Display, Placeholder, and Hide.
- **Navigation and annotations.** The contents panel opens chapters and named sections from an EPUB 2 or EPUB 3 table of contents. The reader supports page and volume keys, footnote previews, bookmarks, and StarDict lookup. Select text to save a highlighted clipping. You can revisit the passage and optionally sync clippings. The reader also appends excerpts to `My Clippings.txt` when shared storage is writable.

The reader lays out one chapter at a time. It restores your place after rotation or reopening and exchanges KOReader/CrossPoint XPaths for text in well-formed XHTML. Older chapter/offset records remain readable. If a location cannot be resolved, the fallback is a chapter-weighted percentage. Sync keeps the latest unsent position per book. New books use the firmware’s default document ID, the MD5 of the filename including its extension. Existing cached IDs and unambiguous synced-library matches take precedence. For chapters over the 1 MiB limit or books with DRM-protected chapters, long-press the book and choose **Open with** to use a compatible reader.

#### CrossPoint 2.0 and 2.1 reader features

- **Line Spacing** uses the selected font size as its baseline. Choose 0%, +10%, +20% (default), +30%, +45%, +60%, or +75% extra spacing. On upgrade, Tight, Normal, Wide, and Extra wide become +10%, +20%, +30%, and +45%.
- Tap an internal link to open its chapter or named passage. **Back** returns to the previous reading position. The **Links and Footnotes** panel also offers note previews. In paged mode the reader keeps headings with following text and avoids leaving one line of a paragraph alone when space permits. Explicit publisher page breaks take precedence.
- With **Book's Embedded Style** enabled, **Publisher Fonts** can use the EPUB's embedded TTF, OTF, and TTC files. **Ignore Body Font** keeps the selected body face while allowing the publisher's specialty faces. Choose **Off** or **All Text** to override the default.
- Long-press a bookmark to rename or delete it. Manual **Sync** exchanges bookmarks and uploads queued reading sessions when the server offers the CrossPoint bookmark API. Position sync also works on older servers. Existing local bookmarks gain a portable position when their chapter is opened.

Remaining firmware differences include ruby annotation placement, vocabulary history and recursive dictionary lookup, and dithered black-and-white rendering of EPUB illustrations. [Firmware reader guide](https://github.com/crosspoint-reader/crosspoint-reader/blob/2.1.0rc/USER_GUIDE.md)

### Launcher and catalogs

On the Xteink S4, put a JPG, JPEG, PNG, BMP, or GIF in the shared `Pictures` or `Wallpaper` folder. Open **Settings → Appearance → Sleep and power-off images**. In the device’s Wallpaper app, choose **Lock screen wallpaper → WallPaper Type → Customized Wallpaper** and select your picture. To use the same image at shutdown, repeat under **Power off wallpaper**. The S4 saves a separate copy for each screen, so repeat both selections when changing the picture.

On a rooted Xteink S4, turn on **Settings → Appearance → Set both wallpapers with root** and grant CrossPoint access in your root manager. Tap **Choose one image for both screens** to set the sleep and power-off pictures together. CrossPoint can browse shared storage if the system image picker is missing. The switch starts off. Turning it off keeps the current images and returns future changes to the device’s Wallpaper app.

**Settings → Appearance → Use current book cover** follows the current Kindle, Libby, or local EPUB shown on Home. On a rooted S4, enable **Set both wallpapers with root** to apply each cover to both screens. On an unrooted S4, CrossPoint saves the artwork in shared `Pictures`. Choose it under **Customized Wallpaper** for sleep and power off when you change books. On other Android readers, select **Sleep Screen → Book Cover** to update the Android lock wallpaper.

If Kindle or Libby does not expose a current title or cover, use **Find a book cover** and enter the title and optionally the author. This also works on an unrooted S4. It saves the matching cover in Pictures. With root enabled, it applies the cover directly.

On other Android readers, use **Settings → Appearance → Sleep Screen → Custom**. CrossPoint uses the Android image picker when available and can browse shared storage directly if the device has no picker.

Low-memory changes include sampled RGB565 covers capped at 600 pixels on either dimension, disk metadata caching, deduplicated directory traversal and background jobs, smaller app icons on low-RAM devices, no artificial boot delay, and R8/resource shrinking. Cover fetching stops between requests when leaving the launcher. The reader loads no WebView and lays out only the current chapter. No new runtime dependencies were added; unused Coil and Navigation dependencies were removed.

OPDS 1 Atom and [OPDS 2 JSON](https://specs.opds.io/opds-2.0) catalogs are detected automatically. The browser supports navigation, grouped publications, facets, first/previous/next/last pages, RFC 6570 search fields, OpenSearch descriptors, publication details and covers, shelf links, and acquisition choices with prices, availability, copies, and holds. Indirect acquisition responses open their publication details for the next action. HTML purchases/subscriptions open in the browser; PDF and Readium LCP licenses open in compatible installed apps. DRM decryption is not part of the built-in EPUB reader.

[OPDS authentication](https://drafts.opds.io/authentication-for-opds-1.0.html) supports Basic, OAuth password, and browser/implicit flows with token refresh. Credentials require HTTPS and are never forwarded to another origin. Browser login allocates a WebView only during sign-in. Anonymous HTTP catalogs remain available for local servers. Each catalog can also carry up to two custom request headers (for example Cloudflare Access service-token headers), set in the server editor; like credentials, they are sent only to the catalog's own origin and scheme. Feed bodies are bounded to 2 MiB and 64 JSON nesting levels; covers stream to disk before sampled decoding. History stores URLs rather than previous feed bodies. Downloads are capped at 512 MiB, validated before publication, cancellable, and never overwrite an existing book.

Build and checks:

```sh
./scripts/check-reader.sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w com.crosspoint.launcher.test/com.crosspoint.launcher.IntegrationChecks
```

The standalone parser check covers spine order, encoded paths, missing chapters, oversized entries, XML entities, and encryption. Native instrumentation checks the sync contract with fake HTTPS responses (no production accounts), redirects without credentials, cover downsampling/cache reuse, offline retry/conflicts, reader paging/font changes/saved-position restoration, OPDS parsing/search/authentication/acquisitions, and a reader sync round trip from a firmware-style XPath through upload and fresh-local-state restoration. Offline reading and retries are exercised without production accounts. A locally built release APK is unsigned; the APK at android.crosspointreader.com is the signed release. Real low-RAM/e-ink hardware, live catalog OAuth providers, and cross-device sync accounts still need device validation.

Lists use Android's standard lazy scrolling for menus, libraries, catalogs, search results and settings. Chapter selection uses a native scrollable dialog. The 480×800 / 219 dpi S4 retains compact spacing and a single-screen sign-in form with a top-right Skip action. The CrossPoint wordmark uses the original outlined Lora SemiBold lettering from `crosspoint-tools`, rendered as an Android vector. Compact-layout instrumentation checks the form with the keyboard open and verifies that scrolling reaches every row without paging controls.

### Android landing page

`update-service/public/index.html` and `style.css` serve the landing page at
<https://android.crosspointreader.com>. It uses the same static Worker as the update
feed; `/crosspoint.apk` always points to the current signed release. No frontend
build or JavaScript is required. The screenshots are actual emulator captures
of the app at 480 × 720 with a public-domain sample book: Home (including OPDS Browser), EPUB reader, and Settings. The reader capture uses `update-service/screenshot-book.css` applied to the first
chapter of the sample EPUB for a compact heading and three-line drop cap. It is
rendered by the app, not composited onto the screenshot. The favicon comes from
the Android vector asset.

Preview with `python3 -m http.server 8765 --directory update-service/public`.
Before deploying, run `python3 scripts/check-landing.py`; this also checks that the
ignored APKs match `latest.json`. A fresh checkout needs the current `latest.json`,
its versioned APK, and `crosspoint.apk` in `update-service/public` before a site-only
deploy. Preserve these release files so the existing updater keeps working.
Deploy website-only changes with `cd update-service && npx -y wrangler deploy`.
Normal `scripts/release.sh` runs also publish the landing page without removing it.

`scripts/changelog.py` writes `update-service/public/changelog.html` from git history, and `scripts/release.sh` runs it for each release. A commit is listed when it changes `app/src/main` and is not typed `chore:`, `test:`, `docs:`, `ci:`, `build:`, `refactor:`, or `style:`. The entry is the commit subject. To word it for readers, add a `Changelog: <text>` line to the commit message; `Changelog: skip` hides the commit. To write a release’s notes by hand, add its version to `scripts/changelog-notes.json` before releasing; those notes replace the commit entries for that version.

To build a signed APK on Atlas without publishing, run
`scripts/with-release-key.sh ./gradlew --no-daemon :app:assembleRelease` with the
Android SDK and JDK configured. The helper reads the **CrossPoint Android release signing**
item in the **Personal** Proton Pass vault and removes its temporary keystore when the build exits.
On a Mac with `~/.android/crosspoint-release.jks`, it uses that keystore and the
`crosspoint-release-keystore` Keychain entry.
