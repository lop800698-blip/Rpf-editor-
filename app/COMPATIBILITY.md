# Compatibility Matrix — GTA V Universal RPF Editor

Archive compatibility is determined from **actual binary header contents and internal entry structures**, never from filenames alone.

## Supported Archive Formats

| Format / Flag | Magic / Value | Read & Browse | Extract | Edit & Rebuild | Notes |
| --- | --- | :---: | :---: | :---: | --- |
| RPF7 Unencrypted (`NONE`) | `0x52504637` / `0x00000000` | Yes | Yes | Yes | Full sector-aligned rebuild & validation |
| RPF7 Open (`OPEN`) | `0x52504637` / `0x4E45504F` | Yes | Yes | Yes | Standard mod-ready GTA V format |
| RPF7 Nested (Uncompressed) | `.rpf` inside RPF7 | Yes | Yes | Read Parent | Zero-copy `SubRangeDataSource` browsing |
| RPF7 Nested (Compressed) | `.rpf` (DEFLATE) inside RPF7 | Yes | Yes | Read Parent | Extracted cleanly to app cache for browsing |
| RSC7 Resource Entries | Bit 31 set (`0x80000000`) | Inspect/Hex | Yes (with 16B hdr) | Replace Raw | Raw compiled bytes preserved verbatim |

## Unsupported Formats (Safely Blocked)

| Format / Flag | Magic / Value | Behavior |
| --- | --- | --- |
| RPF7 AES-256 Encrypted | `0x0FFFFFF9` | Detected & locked; clear error shown (proprietary keys not bundled) |
| RPF7 Rockstar NG Cipher | `0x0FEFFFFF` | Detected & locked; clear error shown (key tables not bundled) |
| Unknown Custom Cipher | Any other u32 | Refused read-only to prevent archive corruption |
| RPF7 Big-Endian (PS3/X360) | `0x37465052` on disk | Detected as Big-Endian console variant; unsupported |
| RPF0 / RPF2 / RPF3 / RPF4 / RPF6 / RPF8 | Legacy/RDR2 magics | Clear diagnostic identifying the detected RAGE version |

## GTA V Android Native Port Compatibility

- **Android Native Port 2.5**: Compatible with unencrypted (`NONE`/`OPEN`) little-endian RPF7 archives. Port marker detection identifies layouts from entry contents.
- **Android Native Port 3.0**: Compatible with unencrypted (`NONE`/`OPEN`) little-endian RPF7 archives.
- **Other Custom Android Ports**: Supported wherever standard little-endian RPF7 headers, 512-byte sectors, and raw DEFLATE/uncompressed payloads are used.

## Known Limitations

1. **Encryption Keys**: Proprietary GTA V AES/NG decryption keys are intentionally not shipped. Encrypted retail archives must be decrypted externally or converted to `OPEN` format before editing.
2. **RSC7 Recompilation**: Textures (`.ytd`), models (`.ydr`, `.yft`), and collisions (`.ybn`) are **not** recompiled in-place. Replacing an RSC7 entry expects an already compiled standalone RSC7 file (starting with `"RSC7"` header).
3. **24-bit RPF7 Binary Limits**: Binary entry compressed size is capped by the RPF7 specification at 16 MiB (`0xFFFFFF`). Payloads larger than 16 MiB compressed are automatically stored uncompressed. Maximum archive offset sector is `0xFFFFFF` (~8 GiB) for binary entries and `0x7FFFFF` (~4 GiB) for resource entries.
4. **Instrumented Testing**: In this cloud build container, no Android Emulator or ADB is attached; automated tests run on the JVM via JUnit 4 and Robolectric (API 36).
