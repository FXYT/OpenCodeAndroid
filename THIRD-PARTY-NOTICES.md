# Third-party notices

OpenCode for Android builds on OpenCode and on other open-source projects. This
file records the components that are included in the APK or its embedded
engine, with the license and source used. Full license texts are available at
the linked upstream projects.

## OpenCode

- Project: OpenCode (CLI, engine, web UI, desktop UI)
- Copyright: the OpenCode contributors / SST
- License: MIT
- Source: <https://github.com/sst/opencode>
- The MIT text is reproduced in [`LICENSE`](LICENSE).

## Android shell and libraries

| Component | License | Source |
| --- | --- | --- |
| AndroidX Core, Activity, WebKit, Splashscreen | Apache-2.0 | <https://android.googlesource.com/platform/frameworks/support> |
| Kotlin standard library | Apache-2.0 | <https://github.com/JetBrains/kotlin> |
| Gradle / Android Gradle Plugin | Apache-2.0 | <https://github.com/gradle/gradle> |
| Chromium WebView | BSD-style + third-party notices | system component, provided by the device |

## Embedded engine runtime

| Component | License | Source |
| --- | --- | --- |
| Bun (engine runtime) | MIT | <https://github.com/oven-sh/bun> |
| ripgrep 15.2.0 (`librg.so`) | MIT / Unlicense (dual) | <https://github.com/BurntSushi/ripgrep> |
| Git 2.56.0 (`libgit.so`, `libgitremote.so`) | **GPL-2.0** | <https://git-scm.com/> — source tarball from <https://www.kernel.org/pub/software/scm/git/> |
| zlib 1.3.2 | zlib license | <https://zlib.net/> |
| mbedTLS 3.6.7 | Apache-2.0 | <https://github.com/Mbed-TLS/mbedtls> |
| curl 8.23.0 | curl license (MIT-like) | <https://curl.se/> |
| CA bundle | Mozilla Public License 2.0 (data) | <https://curl.se/docs/caextract.html> |
| Shiki / highlight.js (Preview fallback) | MIT | <https://github.com/shikijs/shiki>, <https://github.com/highlightjs/highlight.js> |
| Pierre diffs | MIT | <https://github.com/pierrecomputer/pierre> |

### GPL source availability

Git 2.56.0 is distributed inside the APK as native companion binaries
(`libgit.so`, `libgitremote.so`), built from the unmodified upstream release
tarball (hash-pinned in `packages/android/script/build-git-android.ts`) with
zlib 1.3.2, mbedTLS 3.6.7 and curl 8.23.0 by
`packages/android/script/build-companions-16k.sh`; the complete build recipe
is published in this repository. For three years from the date of
distribution, the corresponding source is available from that script and, on
request, from the maintainers through
<https://github.com/FXYT/OpenCodeAndroid/issues>.

## Fonts and brand assets

The UI ships the fonts that upstream OpenCode ships (Inter and JetBrains Mono,
SIL Open Font License 1.1) and platform brand marks used only to link to their
own services. GitHub, Telegram, Instagram, Discord and OpenCode names and logos
are trademarks of their respective owners; this project claims no affiliation
beyond being an independent port of OpenCode.

## Icons

Launcher and notification icons are derived from the OpenCode desktop Android
icons (MIT). The notification monochrome mark is a vector adaptation of the
same mark.

If you believe a component is missing from this notice, please open an issue
and it will be corrected in the next release.
