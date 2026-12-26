Looking to report an issue or request a source/extension? For extension requests, use [ProjectNox-org/project-nox-requests](https://github.com/ProjectNox-org/project-nox-requests); for app issues, open an issue in [ProjectNox-org/project-nox-app](https://github.com/ProjectNox-org/project-nox-app/issues).

---

Thanks for your interest in contributing to **Project Nox App**!

# Code contributions

Pull requests in `ProjectNox-org/project-nox-app` are welcome under the terms of [`LICENSE`](LICENSE) (**GNU Affero General Public License v3.0 — `AGPL-3.0-only`**) and [`NOTICE`](NOTICE).

## Prerequisites

Before starting, familiarity with the stack is expected:

- [Android development](https://developer.android.com/) and Gradle Kotlin DSL
- [Kotlin](https://kotlinlang.org/) & Jetpack Compose
- C++ / JNI (when working on native modules such as `:dbnet-native` or `:ppocr-sdk`)

### Tools

- [Android Studio](https://developer.android.com/studio)
- JDK 21 and Android SDK matching `gradle/libs.versions.toml`
- Android device or emulator with Developer Options enabled to verify changes

# Licensing compliance

- New contributions submitted to this repository are licensed under **`AGPL-3.0-only`** ([`LICENSE`](LICENSE)).
- Upstream components retain their original copyright notices and licenses (`Apache-2.0` in [`LICENSE-APACHE`](LICENSE-APACHE), `GPL-3.0-only`, `LGPL-3.0-only`, `MIT`, `BSD-3-Clause`, and `OFL-1.1` in [`LICENSES/`](LICENSES/) and [`NOTICE`](NOTICE)). Never strip or alter existing upstream copyright/license headers.

# Forks

Forks are allowed so long as they comply with [`LICENSE`](LICENSE) (`AGPL-3.0-only`), [`LICENSE-APACHE`](LICENSE-APACHE), and [`NOTICE`](NOTICE) (including preserving copyright notices and Corresponding Source obligations under AGPLv3 Sections 4, 5, 6, and 13).

Under AGPLv3 Section 7(e) and Apache-2.0 Section 6, when distributing or building a fork, remember to:

- Avoid trademark or brand confusion with Project Nox:
  - Change the application name, branding, and app icon.
  - Point or disable the [app update checker](app/src/main/java/eu/kanade/tachiyomi/data/updater/AppUpdateChecker.kt) so it does not query `ProjectNox-org/project-nox-app` or impersonate official builds.
- Avoid Android package/install conflicts:
  - Change `applicationId` in [`app/build.gradle.kts`](app/build.gradle.kts).
- Keep telemetry disabled or use your own configuration:
  - By default Project Nox builds with `Config.includeTelemetry = false` (`telemetry/src/foss`). If enabling telemetry in a custom flavor, supply your own configuration instead of third-party credentials.

# Repository hygiene

Keep internal development round reports, temporary audits, and agent scratchpads outside this public repository. Only user- or contributor-facing documentation, changelogs, legal notices, and maintained technical references should be committed.
