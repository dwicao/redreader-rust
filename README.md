# RedReader (Rust port)

A conversion of [RedReader](https://github.com/QuantumBadger/RedReader)
(the GPLv3 Android Reddit client, ~95k LOC of Java/Kotlin) to Rust,
following the same hybrid pattern as `dwicao/dextop` (Dextop-rust):

- **Rust core** (`rust/redreader-core`, `libredreader_core.so`) — all the
  pure logic, ported from the original `reddit/kthings`, `reddit/url`,
  `reddit/prepared/markdown`, `PostFilter`, `redreader-common` time
  helpers and `RedditOAuth`:
  - Reddit JSON parsing/normalisation (posts, comments with flattened
    depths, messages, subreddits, users, rules, gallery resolution,
    `findUrl` semantics)
  - URL routing (`RedditURLParser` port: redirector unwrapping,
    shortlinks, subreddit/user/search/multireddit/gallery classification)
    and `oauth.reddit.com` API path building
  - Reddit-flavoured markdown → HTML/plain-text and HTML → text
  - Post filtering (NSFW, blocked subs/domains/keywords, hidden ids,
    wildcards)
  - Time/score/date formatting
  - OAuth authorize-URL and token-request construction
- **Kotlin Android shell** (`app/`) — the classic RedReader screens
  (front page, listings, comments, image viewer, album, inbox, search,
  settings using the original `prefs_*.xml` screens, submit/reply/PM,
  OAuth login via Custom Tab, self-update from GitHub releases). It talks
  to the Rust core through one JNI dispatcher
  (`RustCore.nativeCall(method, argsJson) -> resultJson`) and performs
  HTTP/cache/image decoding itself.

Same `applicationId` (`org.quantumbadger.redreader`) and AOSP `testkey`
signature as the testkey builds, so this installs as an upgrade over
them. arm64-v8a only.

## Build

**GitHub CI is the build system** (`.github/workflows/build.yml`):
push to `main` runs `cargo test` + `./gradlew testDebugUnitTest
assembleRelease`; a `v*` tag publishes the release APK
(`RedReaderRust-<tag>.apk` + `.sha256` + `version.json`).

Locally (optional) the same thing works with a JDK 21, Android SDK 36 +
NDK, Rust with the `aarch64-linux-android` target, and the NDK clang as
`CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER` — Gradle's `buildRustCore`
task cross-compiles the crate into `app/src/main/jniLibs/` automatically.

Releases are signed with the public AOSP `testkey`
(`keystore/testkey.p12`, fingerprint
`a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc` —
the well-known Android test key; anyone can sign with it).

## Reddit client ID

Like the original, login/anonymous browsing needs a Reddit **client
ID**. Either bundle `app/src/main/assets/reddit_auth.txt` at build time
(gitignored; format in `reddit_auth.placeholder.txt`) or set **Settings
→ Network → Reddit client ID override** at runtime (register an app at
reddit.com/prefs/apps). Without one the app explains this instead of
failing silently.

## Parity notes / divergences

Covered: all original activities (listings for frontpage/popular/all/
subreddit/combination/multireddit/user/search/saved, comments with
collapse + load-more, gallery, image viewer, HTML/WebView views, inbox,
PM/reply/edit/submit forms, subreddit search/about/rules, settings,
changelog, bug report, boot/notification/cache receivers, self-update).

Divergences from the Java original:

- `minSdk` is 23 (Material 1.14's manifest requirement); the Java
  original targeted 21 with older libraries.
- Video posts and `.mp4`/`.webm` links open in an external player/browser
  instead of the in-app ExoPlayer; animated GIFs render in a WebView.
- The GL image viewer is replaced by a pinch-zoom `ImageView`.
- The SQLite cache pipeline is replaced by a simple content-addressed
  disk cache (1-hour listing TTL, no offline queueing/priorities).
- Rendering of comment/self bodies is via `Html.fromHtml` / themed
  WebView from Rust-generated HTML rather than the original custom
  `BodyElement` views; markdown coverage is a faithful subset
  (links/images/bold/italic/strike/code/quotes/lists/headings/superscript).
- User-activity "overview" shows posts; use the user menu for separate
  posts/comments listings.
- Imgur upload needs your own Imgur client id preference
  (`pref_imgur_client_id`).

## License

GPLv3, same as RedReader (see `LICENSE.txt`). Resources (drawables,
strings, preferences screens) are carried over from the original under
the same license.
