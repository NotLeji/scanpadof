# Repository Guidelines

## Project Overview

ScanPadof (`com.leji.scanpadof`) is a lightweight Android 12+ (`minSdk = 31`, `compileSdk = 37.1`, `targetSdk = 36`) PDF scanner built with native Kotlin, Jetpack Compose Material 3 Expressive, Google ML Kit Document Scanner + Text Recognition, Room 3 with SQLite FTS4, and Android's native `PdfDocument` API.

## Architecture & Data Flow

- **UI (`ui/`)**: Single-activity Jetpack Compose app (`MainActivity`) using Compose Navigation (`library` -> `editor/{docId}`), `MaterialExpressiveTheme` (`dynamicLightColorScheme`/`dynamicDarkColorScheme`, `MotionScheme.expressive()`), and `MainViewModel`.
- **Scanning & OCR (`engine/`)**: `ScannerLauncher` configures Play Services ML Kit Document Scanner (`SCANNER_MODE_FULL`, `RESULT_FORMAT_JPEG`). `OcrEngine` runs on-device Latin OCR on EXIF-normalized bitmaps (`BitmapLoader`).
- **PDF Generation (`engine/PdfBuilder.kt`)**: Streams pages one at a time as `RGB_565` downsampled bitmaps (`PdfMath`), writes atomically via a `.tmp` file, applies preset scaling (`EMAIL` 1000px, `STANDARD` 1600px, `PRINT` 2400px), and draws an invisible `Color.argb(1, 0, 0, 0)` `textScaleX`-aligned OCR layer when searchable PDF is enabled.
- **Persistence (`data/`)**: `AppDatabase` (Room `3.0.3` + `AndroidSQLiteDriver`) stores `FolderEntity`, `DocumentEntity`, `PageEntity`, and `DocumentFtsEntity` (`@Fts4`, `TOKENIZER_UNICODE61`). `DocumentRepository` serializes all per-document mutations and PDF rebuilds behind a per-document `Mutex`.

## Key Directories

- `app/src/main/java/com/leji/scanpadof/data/`: Room 3 entities, DAO, FTS4 helpers, database, and repository.
- `app/src/main/java/com/leji/scanpadof/engine/`: ML Kit scanner/OCR wrappers, EXIF-aware bitmap loader, PDF builder, math helpers, and `FileProvider` share helper.
- `app/src/main/java/com/leji/scanpadof/ui/`: `MainViewModel`, Material 3 Expressive theme (`ui/theme/`), and Compose screens (`ui/screens/`).
- `app/src/test/java/com/leji/scanpadof/`: JVM unit tests (`DocumentHelpersTest`, `PdfMathTest`).
- `design/`: FigCraft source (`scanpadof-ui.figcraft`) and exported preview (`scanpadof-ui-preview.png`).
- `.github/workflows/`: CI and release pipeline (`android-ci.yml`).

## Development Commands

> **Build Constraint**: **MUST use GitHub Actions for all builds and tests.** Do NOT install Android SDK, NDK, or local Gradle caches on the developer machine (local storage is intentionally constrained).

- **Trigger CI on push/PR**: push commits to `main` (runs `gradle testDebugUnitTest assembleDebug --no-daemon` and uploads `scanpadof-debug-apk`).
- **Watch latest CI run**:
  ```bash
  gh run list --limit 1
  gh run watch <run-id> --exit-status
  ```
- **Build R8 release APK via CI**:
  ```bash
  gh workflow run android-ci.yml -f release=true
  ```
- **Publish GitHub Release (requires `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` secrets for signing)**:
  ```bash
  git tag v0.1.0 && git push --tags
  ```

## Code Conventions & Common Patterns

- **Manual DI**: Dependencies are wired in `ScanPadofApp` (`AppContainer`) and injected via `MainViewModel.Factory` (no Hilt/Dagger).
- **Concurrency & File Safety**: Acquire `docLock(documentId)` before reading/mutating document rows or rewriting PDFs. Copy `ContentResolver` URIs to disk outside `db.withWriteTransaction` and delete old files only after DB and PDF writes succeed.
- **Activity Recreation**: Persist pending launcher targets with `rememberSaveable` primitives (`TARGET_NEW` / `TARGET_APPEND` / `TARGET_REPLACE`) rather than in-memory `remember` objects.
- **Low-RAM Discipline**: Always decode with `inJustDecodeBounds = true` + `PdfMath.calculateInSampleSize` via `BitmapLoader.decodeOriented`, use `RGB_565` in `PdfBuilder`, and `recycle()` bitmaps in `finally`.
- **AGP 9 Built-in Kotlin**: `app/build.gradle.kts` must NOT apply `org.jetbrains.kotlin.android`. Align Kotlin version (`2.4.21`) in `gradle/libs.versions.toml` and root `build.gradle.kts`.

## Important Files

- `gradle/libs.versions.toml`: Pinned toolchain and dependency versions (AGP `9.5.3`, Compose BOM `2026.11.01`, Room 3 `3.0.3`, KSP `2.3.6`).
- `app/build.gradle.kts`: `compileSdk` `37.1` block, `minSdk = 31`, R8 release config, env-based signing.
- `.github/workflows/android-ci.yml`: Gradle `9.6.0` + JDK 17 CI and release APK workflow.
- `app/proguard-rules.pro`: Keep rules for `com.leji.scanpadof.data.**` and `com.google.mlkit.**` under R8 full mode.
- `app/src/main/res/xml/file_paths.xml` & `app/src/main/AndroidManifest.xml`: `FileProvider` and ML Kit OCR metadata.

## Runtime & Tooling Preferences

- **GitHub Actions Runner**: `ubuntu-latest`, Temurin JDK `17`, Gradle `9.6.0` (via `gradle/actions/setup-gradle@v4`, no binary `gradle-wrapper.jar` in repo).
- **UI Design Tool**: Edit mockups in `design/scanpadof-ui.figcraft` via the `figcraft` MCP server before major UI changes.

## Testing & QA

- Pure Kotlin/JVM unit tests live in `app/src/test/java/com/leji/scanpadof/` using JUnit 4 (`junit:4.13.2`). Keep testable logic (`PdfMath`, `DocumentHelpers`) free of Android framework calls so `testDebugUnitTest` runs cleanly without Robolectric.
- Every push to `main` must pass `testDebugUnitTest` and `assembleDebug` in GitHub Actions; changes touching ProGuard, Room entities, or ML Kit must also be verified with `gh workflow run android-ci.yml -f release=true` (`assembleRelease`).
