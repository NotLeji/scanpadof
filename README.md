# ScanPadof

Lightweight Android 12+ (`minSdk = 31`) PDF scanner built with native Kotlin, Jetpack Compose Material 3 Expressive, Google ML Kit Document Scanner, offline ML Kit OCR, and Android's native `PdfDocument` API. Designed for low-end devices and Microsoft Office document workflows.

## Features

- **Document Scan & Cleanup**: Auto-edge detection, manual corner adjustment, rotation, filters, and ML shadow/stain/finger cleanup via `play-services-mlkit-document-scanner` (`SCANNER_MODE_FULL`).
- **Multi-Page Editor**: Reorder pages, add pages, re-crop/clean any page, or delete pages before sharing.
- **Offline OCR & Searchable PDF**: Extract text on-device (`Copy Text` for Word/Excel/Outlook) and embed an invisible selectable text layer inside exported PDFs.
- **Office Compression Presets**: `Email (<1 MB)` (150 DPI), `Standard` (200 DPI), and `Print Quality` (300 DPI) with low-RAM streaming bitmap decode (`RGB_565` + `inSampleSize` + immediate recycle).
- **Local Library & FTS4 Search**: Room 3 + SQLite FTS4 instant search across file names and recognized OCR text, organized by folders.
- **Material You Expressive**: Wallpaper-adaptive dynamic light/dark themes and expressive motion (`MaterialExpressiveTheme`).

## GitHub Actions CI & Signed Releases

Every push to `main` and pull request runs `gradle testDebugUnitTest assembleDebug` and uploads `scanpadof-debug-apk` as a workflow artifact.

To publish **signed Release APKs** on version tags (`v*`) or manual workflow dispatch:

1. Generate an upload keystore once:
   ```bash
   keytool -genkey -v -keystore release.keystore -alias scanpadof -keyalg RSA -keysize 2048 -validity 10000
   ```
2. Base64-encode the keystore and add these 4 repository secrets in **Settings > Secrets and variables > Actions**:
   - `KEYSTORE_BASE64`: `base64 -w 0 release.keystore`
   - `KEYSTORE_PASSWORD`
   - `KEY_ALIAS`: `scanpadof`
   - `KEY_PASSWORD`
3. Tag a release (`git tag v0.1.0 && git push --tags`) to build and attach the signed APK to GitHub Releases.

## Design Source

UI mockups are stored in [design/scanpadof-ui.figcraft](design/scanpadof-ui.figcraft).

## License

MIT — see [LICENSE](LICENSE).
