# GTA V Universal RPF Editor

A native Android (Kotlin + Jetpack Compose + Material 3) utility for inspecting, extracting, editing, and safely rebuilding GTA V **RPF7** archives on Android 10–17 using **Storage Access Framework (SAF)** with zero broad storage or root permissions.

## Module Architecture

The RPF engine under `app/src/main/java/com/example/rpf/` is completely independent from the Android UI:

1. `model/RpfModels.kt` — Constants, RPF7 headers, sealed entry models, encryption/compression enums, validation & compatibility models.
2. `parser/Rpf7Parser.kt` — Byte-accurate little-endian RPF7 header, TOC, extended >16 MiB resource size decoding, name table reader, and cycle-checked directory tree builder.
3. `reader/RpfDataSource.kt` — Streaming random-access readers (`FileChannelDataSource`, `ByteArrayDataSource`, zero-copy `SubRangeDataSource` for nested uncompressed `.rpf` archives).
4. `compression/RpfCompressionEngine.kt` — Raw DEFLATE (RFC 1951) and ZLIB (RFC 1950) detection, bounded streaming inflation/deflation, and RSC7 page-flag size calculation.
5. `encryption/RpfEncryptionDetector.kt` — Accurate identification of `NONE` (`0x00000000`), `OPEN` (`0x4E45504F`), `AES` (`0x0FFFFFF9`), `NG` (`0x0FEFFFFF`), unknown ciphers, and Big-Endian console headers.
6. `extraction/RpfExtractor.kt` — Single/selected/folder/full streaming extraction with Zip-Slip path sanitization, cancellation, bounded text preview, and 4 KiB paged hex slicing.
7. `editor/RpfEditorSession.kt` — Non-destructive staged edit queue (`ReplaceFile`, `AddFile`, `CreateFolder`, `RenameEntry`, `DeleteEntry`) with conflict validation and virtual tree projection.
8. `rebuilder/Rpf7Rebuilder.kt` — Sector-aligned (512-byte) streaming RPF7 rebuilder with verbatim raw payload preservation, deduplicated names table reconstruction, temp-file safety, and post-rebuild validation.
9. `validation/RpfValidator.kt` & `CompatibilityDetector.kt` — Header/bounds/overlap/DEFLATE integrity validator and content-driven compatibility assessment.
10. `logging/RpfLogger.kt` — Thread-safe bounded ring-buffer logger with severity filtering and plain-text export.

UI & Storage Layer:
- `data/SafFileHelper.kt` — Zero-permission SAF reader/writer, `.bak` safety backup creation, nested directory creation via `DocumentsContract`, and hex formatting.
- `data/AppPreferences.kt` — DataStore persistence for theme mode, safety toggles, and recent archives.
- `ui/` — Material 3 Dark/Light adaptive Compose UI (`NavigationBar` on phones, `NavigationRail` on wide screens).

## Requirements & Build

- Android Studio (Koala / Ladybug or newer) or Gradle CLI
- JDK 17+ (compile target Java 11)
- Android SDK API 37 (minSdk 24 / Android 7.0+; designed for Android 10–17)

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

## Safety Guarantees

- **Never overwrites the original archive automatically.** Rebuilding always prompts for a new SAF output document.
- **Backup-first workflow.** Optionally writes a timestamped `.bak` copy to app-private `files/backups/` before rebuilding.
- **Temp-file + validation commit.** Writes rebuilt output to `.tmp`, re-parses and validates structure & compressed streams, and only finalizes upon passing validation.
