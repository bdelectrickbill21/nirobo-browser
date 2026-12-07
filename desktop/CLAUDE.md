# Nirobo Desktop - working notes

Lives INSIDE the same repo as the Android app (github.com/bdelectrickbill21/nirobo-browser), in this
`desktop/` subfolder, with its own workflow `.github/workflows/build-desktop.yml` (separate from the
Android `build.yml`, triggered only when something under `desktop/` changes). It is still a SEPARATE
codebase from the Android app though - Kotlin/WebView code cannot run on Windows/Mac, so this is a new
app built with Electron (Node.js + Chromium), aiming for the same spirit (simple, light, ad/tracker-
aware) but starting from a small feature set and growing it the same way the Android app did.

IMPORTANT: when uploading files for THIS project through the GitHub website, they must land under the
`desktop/` folder (and `.github/workflows/build-desktop.yml` under `.github/workflows/`), not mixed in
at the repo root with the Android `.kt` files.

## How it's built (same no-PC workflow as the Android app)
- User has no Windows/Mac computer of their own, so EVERYTHING is built and tested on GitHub's cloud
  runners via `.github/workflows/build-desktop.yml` - never locally.
- Push to `main` (touching anything under `desktop/`) -> GitHub Actions builds on both
  `windows-latest` and `macos-latest` (`electron-builder`, via `npm run dist`, run with
  `desktop/` as the working directory) -> publishes both installers to a release tagged
  `nirobo-desktop-latest` (deliberately a DIFFERENT tag from the Android app's own `latest` tag, so the
  two don't overwrite each other - and `make_latest: false` so the repo's "Latest release" badge stays
  on the Android release, not this one).
- The sandbox this is developed in has NO internet access for npm installs (same limit as the Android
  Kotlin sandbox had for Gradle/android.jar), so `electron`/`electron-builder` have never actually been
  installed or run here - only `node --check` syntax-checking on the plain `.js` files was possible.
  The FIRST real build is on GitHub Actions; watch that build log carefully the same way the first
  Kidoz build needed watching.

## Known, up-front limitations (told to the user before building)
- **Mac: unsigned.** No Apple Developer account ($99/yr, needs a bank card) - the .dmg is unsigned.
  macOS Gatekeeper will likely refuse to open it with "can't be opened because Apple cannot check it
  for malicious software" (or "is damaged"). Workaround: right-click the app -> Open -> Open anyway,
  or run `xattr -cr "/Applications/Nirobo Browser.app"` in Terminal once. This is a hard limit of not
  having a paid Apple developer account, not a bug.
- **Windows: unsigned too.** No code-signing certificate. Windows SmartScreen will likely show
  "Windows protected your PC" on first run - click "More info" -> "Run anyway". Also not a bug.
- v1 feature set is intentionally small: tabs, address bar (multi-engine search), back/forward/reload,
  one basic built-in ad/tracker blocklist, bookmarks (star button), history (auto-logged). NOT yet
  built: settings page/UI (the hooks `set-engine`/`set-homepage`/`get-bookmarks`/`get-history` exist in
  main.js but there's no visible page for them yet - next thing to add), downloads, private window,
  find-in-page, translate/summarize/listen, dark/light toggle (it's always dark for now).

## File map
- `src/main.js`: Electron main process. One `BrowserWindow`, one `BrowserView` per tab (the actual
  web page), switched by `switchTab`. `BLOCK_HOSTS` is the ad/tracker list (grow this list the same
  way `blocklist.txt` grows on the Android side). `store` is a small JSON file in the OS's per-user
  app-data folder (bookmarks, history, homepage, search engine).
- `src/preload.js`: the only bridge between the chrome UI (index.html/renderer.js) and main.js -
  contextIsolation is on, nodeIntegration is off, same security posture as the Android app avoiding
  AndroidX/extra surface area.
- `src/index.html` + `src/renderer.js`: the tab bar + address bar UI drawn inside the window itself
  (not a native OS menu bar), dark theme only for now.
- `.github/workflows/build.yml`: builds + publishes to the `latest` release, same spirit as Android's
  `build.yml`.

## NEXT (in order)
1. Watch the very first Actions run closely - electron-builder on a brand new project can fail in ways
   that are hard to predict without ever having run it (e.g. missing icon files, NSIS/DMG config
   issues). Fix from the Actions log the same way the Kidoz Android bug was found - get the real
   `error:` text, don't guess.
2. A minimal Settings page (search engine picker, homepage field, clear history button) - the backend
   methods already exist, just needs a small page + a way to open it (e.g. a "..." menu button).
3. Bookmarks/history list pages (right now `get-bookmarks`/`get-history` are wired but nothing shows
   them on screen yet).
4. Grow `BLOCK_HOSTS` using the Android app's `blocklist.txt` as a reference.
5. App icon (currently using electron-builder's default - fine for now, cosmetic only).
