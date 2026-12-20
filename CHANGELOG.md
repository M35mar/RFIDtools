# Changelog

## 2.5.1 – 2026-12-20

### Security & Reliability
- **NFC write-safety**: verified `PWD_AUTH(targetPwd)` + 2-byte `PACK` before writing `CFG0`/`CFG1` in `Type2PasswordTool` and `MfuRestorer` (with config rollback on mismatch); inclusive Ultralight UID rollback with read-back verification and `Warning` state for unverified Classic UID writes; real raw read-back / second-tap verification after `NdefFormatable.format()`; `BackHandler` write guards across all 8 NFC overlays.
- **JNI, C/C++ & Python runtime**: resolved `native_close()` deadlock against Lua `io.read()` via C11 `_Atomic bool` interrupt accessors + `pm3_input_cancel()`; migrated JNI output bridges to `jbyteArray` (full UTF-8 including 4-byte code points); switched `.cmd` queue reader to `getline()`; fixed `pm3.grabbed_output` and unconditional stop hook in `Pm3PythonRunner`.
- **PM3 transports & concurrency**: fixed BLE RX overflow reader wake-up (`BleByteStream`), `Pm3Client` atomic `CONNECTED` publication and `Dispatchers.IO` teardown, `Stop`/`Disconnect` abort during `CONNECTING` (with 10 s SPP timeout), and serialized `streamBuffer` access.
- **NFC protocol correctness**: mandatory trailer access-bit + Key B verification in `MfcRestorer`/`MfcFormatter`, preserved `000000000000` key in `MfcKeyMap` with cooperative `abort`, DESFire legacy mutual `RndA'` verification + Single DES session key + IV recovery, fresh `0xB2` random per `pwdId` in `Iso15693Dumper`, strict `PlusSession` length checks, and `HceEngine` Case 2E extended `Le`.
- **Storage, `FileProvider`, Updater & i18n**: restricted `file_paths.xml` to `cacheDir/shared/` and `cacheDir/updates/`; shared bounded `StreamCopy.copyLimited` on all imports; atomic collision-safe `NfcDumpSaver`; manual HTTPS redirect allowlist (max 5 hops) + 1 MB JSON cap in `UpdateManager`; strict `archiveCode > installedCode` and full multi-signer set comparison in `ApkInstaller`; 100% EN/IT localization (`1114 / 1114` keys) with typed `NfcErrorCode`/`NfcErrorFormatter`.

### Changed
- **Architecture & Compose UI**: decomposed `Pm3ViewModel` into `ExecutionGate`, `ConsoleController`, `FilesController`, and `UpdateController`; introduced `Pm3OverlayHost` with explicit Z-order stack and isolated state collection; async debounced Console search on `Dispatchers.Default`; isolated HCE live log cards + `SavedStateHandle` draft persistence (`active = false` on restore); `TagInspectScreen` migrated to `LazyColumn`; 100% `collectAsStateWithLifecycle()`.
- **Build & CI**: isolated `prepare-pm3.sh` staging into `core/pm3/build/pm3-src/` (leaving `third_party/proxmark3` clean) with per-file patch verification and `build/generated/jniLibs` output; `C_VISIBILITY_PRESET hidden` in `CMakeLists.txt`; pinned GitHub Actions to commit SHAs, scoped `permissions: contents: read` with a dedicated `release` job, and added CI checks for EN/IT `strings.xml` parity, 16 KB ELF alignment, and `JNI_OnLoad` export.

## 2.5.0 – 2026-11-25

### Added
- **Cryptographic ECDSA Originality Verification (`OriginalityVerifier`)**: pure-Kotlin `secp128r1` / `secp192r1` / `secp224r1` verifier with all 21 manufacturer public keys (NXP NTAG21x, Ultralight EV1/AES, NTAG 22x/424 DNA, Classic EV1, Plus EV1/EV2, DESFire EV1–EV3, ST25 TruST25, ICODE DNA/SLIX2, VivoKey, Mikron) + NXP Silicon Wafer coordinate decoder, catching cloned UIDs with copied signatures on first tap.
- **Non-destructive Magic Card Detector & Proxmark3 1-Tap Bridge**: identifies Gen4 GTU (`CF 00...`), unlocked Gen3/UFUID, and 7-byte Classic clones without writing to the tag, plus a 1-tap handoff button from the NFC Inspector straight to the Proxmark3 Console.
- **Bundled PM3 Dictionaries, Quick Keys & MIFARE Classic Formatter**: exposes Proxmark3 `.proxmark3/dictionaries/mfc_*.dic` directly in the phone NFC key pickers, automatically tries the top 24 universal MIFARE keys when no file is selected, and adds a verified **Format Classic** factory reset tool.
- **Italian CIE 3.0 `NIS` (`EF.ID_Servizi`) reader**: free non-PIN inspection of `A0000000308000000009816001` (`EF 1001`) in `EmrtdProbe`.
- **Multi-format Ecosystem & Dump Diff Tool**: bi-directional **Flipper Zero `.nfc` v4** import/export (Classic, NTAG/Ultralight, ISO 15693), **Proxmark3 `.json`** and `.mct`/`.eml` dump loading, full-screen **Compare Dumps (Diff)** tool with Value Block / Trailer / CFG semantic deltas, plus **Visual Access Bits Builder** and **1-tap Fix BCC** in the Dump Editor.
- **Type 2 Password Manager (`Type2PasswordScreen`)**: set or remove `PWD` / `PACK` / `AUTH0` / `PROT` on NTAG21x & Ultralight EV1 tags (with UID-derived key calculators, `AUTHLIM` guard, never setting `CFGLCK`, and mandatory read-back verification).
- **Full ISO 15693 (`NfcV`) Dumper & Restorer (`Iso15693Dumper`)**: full-memory Type 5 dump, lock-status map, NXP ICODE SLIX / ST25 `PRESENT_PASSWORD` (`0xB3`), and verified block-by-block restore.
- **Ultralight C 3DES, NTAG 424 DNA SDM & DESFire DES/2K3DES**: mutual 2-key 3DES (`0x1A`) for Ultralight C, NTAG 424 DNA SUN/SDM URL parser & AES-128 CMAC verifier, and legacy DES/2K3DES (`0x0A`/`0x1A`) support in `DesfireSession`.
- **NDEF Writer Pro & 1-Tap Cloning**: added **vCard 3.0**, **Android App Launcher (AAR)**, **Bluetooth OOB pairing**, `tel:`/`mailto:`/`geo:` presets, and 1-tap NDEF cloning from the Tag Inspector to NDEF Writer or HCE.
- **HCE Card Emulation & Reader Sniffer (`Pm3HostApduService`, `HceEmulatorScreen`)**: NFC Forum **Type 4 NDEF** tag emulation, custom **APDU Responder** with live command/response log, and Android 15+ (`API 35+`) passive **Reader Polling Sniffer** (`PollingFrame` + `Observe Mode`, with Apple ECP detection).

## 2.4.0 – 2026-11-21

### Added
- **Interactive Lua script I/O**: scripts that show prompts or menus (`io.read` / `print` / `core.console`) now stream output live and let you reply directly from the Console with a dedicated waiting-input banner.
- **Phone NFC NDEF Writer & Formatter**: write URL/URI, UTF-8 Text, Wi-Fi (WSC) credentials or erase any NFC Forum Type 1–5 tag, with automatic `NdefFormatable` formatting, capacity checks and mandatory read-back verification.
- **Deep Type 2 inspection (`Type2InspectProbe`)**: automatic first-tap inspection of MIFARE Ultralight EV1/AES and NTAG21x chips — 32-byte NXP ECC Originality Signature (`READ_SIG 0x3C`), monotonic counters + tearing flags (`0x39`/`0x3E`), static locks, NDEF CC, and `CFG0`/`CFG1` security decoding (`AUTH0`, `PROT`, `CFGLCK`, `AUTHLIM`, `NFC_CNT_EN`).
- **Expanded NFC chip & protocol coverage**:
  - Full Type 2 dumping (`MfuReader`) across MF0UL11/21, Ultralight AES, NTAG210/212/213/213F/213TT/215/216/216F (using `FAST_READ 0x3A` for large tags) plus legacy Ultralight / Ultralight C fallback.
  - ISO 15693 extended commands (`0x30`–`0x33`, `0x3B`, `0x2C`) for >256-block tags (e.g. ST25DV16K/64K), 8-byte Type 5 CC (`0xE2`), and IC model identification (ICODE SLIX/SLIX2, ST25TV/DV, TI Tag-it HF-I).
  - Extended ISO-DEP AID catalog: PagoBANCOMAT, V Pay, RuPay, MIR, FIDO2/WebAuthn, OpenPGP Card, Italian CIE 3.0, and Calypso Italia / BIP.
- **Upgraded APDU Console**: 7 one-tap APDU presets, color-coded status words (`9000`/`9100`, `61xx`/`91AF`, errors) and 1-tap log copy.

### Changed
- **PC-fidelity Console & maximized terminal space**:
  - Real Proxmark3 PC ANSI colors preserved in the native grabber, full SGR parser (16/256/TrueColor) + token highlighter, Wrap/Wide toggle, live search and ↑/↓ command history.
  - Default console font size set to **8 sp**; `CMD` and **PM3 Tools** (with Quick Commands) unified inside the Console tab.
  - Compact **Connect / Disconnect** pill moved into the top bar next to the USB/BT status badge; removed the duplicate `CMD` header and line counter inside the terminal for maximum output visibility.
- **Theme & Navigation redesign**: crisp Deep Dark default (`dynamicColor = false`), new **Nordic Ocean Petrol** Light theme, distinct high-contrast TopBar & BottomBar with dividers, and **Dump** as the default filter in the Data tab.

### Fixed
- **Native JNI & Coroutine hardening**: UTF-8 sanitization before `NewStringUTF`, thread-safe grabber/close locking, atomic interrupt flag, `NonCancellable` cleanup in `Pm3Client`, Bluetooth disconnect abort during active commands, and `pm3.grabbed_output` in the embedded Python bridge.
- **FeliCa Type 3 protocol**: proper 2-byte Block List Element (`0x80`), Attribute Information Block (block 0) parsing and NDEF read starting from block 1.
- **Performance & Safety**: USB Binder IPC only on timeout/error, O(N) console line buffer, inline SHA-256 + streaming cap + HTTPS redirect check in `UpdateManager`, large-log sharing via `FileProvider`, 2 MB cap on imported key files, lazy IO license loading, and accurate 7-byte UID inspection notes.

## 2.3.2 – 2026-11-11

### Fixed
- **`.cmd` scripts now actually run.** `script run foo.cmd` only pushes the
  file onto a queue that the client's interactive loop consumes; the embedded
  client has no such loop, so nothing happened. The queue is now drained after
  every command (`patches/pm3-cmdscript.patch`), nested scripts included, and
  the Stop button interrupts the remaining lines.

### Changed
- Console buttons are now **Copia**/**Copy** and **Condividi**/**Share**,
  without the redundant "tutto"/"log".
- The console font size can go down to **8 sp** (was 10), useful with long
  identifiers on small screens.

## 2.3.1 – 2026-11-11

### Fixed
- **Command help now appears in the console.** The embedded client forces its
  grabber off while printing a command tree's help (`hf`, `lf`,
  `hf mfu --help`, `help`), so the text went to stdout, which does not exist
  on Android: the console stayed empty. A new client patch
  (`patches/pm3-help-grab.patch`, applied by `scripts/prepare-pm3.sh`) keeps
  the grab bit set, so the help is captured like any other output.

## 2.3.0 – 2026-11-11

### Added
- **Coloured console**, in the spirit of a terminal: the command prompt is
  green and bold, errors red, warnings amber, successes green, tag facts
  (UID/ATQA/SAK/type) cyan, separators purple and hex dumps dim. ANSI colour
  codes emitted by Lua or cmd scripts are parsed and rendered instead of
  appearing as control bytes. A new **Coloured console** switch in Settings
  turns it off. Copy and Share always export plain text.

### Changed
- The **last result** card is gone from the Console: the same information is in
  the coloured log, so the log gets the space back. The card remains on
  **Device → PM3 tools**.

## 2.2.1 – 2026-11-11

### Fixed
- **The USB link no longer drops after about five seconds.** Some Android USB
  stacks report a read timeout as `-1` instead of 0; the driver counted every
  silent read as a controller error and aborted after twenty of them
  (20 x 250 ms = 5 s). A slow `-1` is now treated as silence, and only fast
  failures count towards the error limit.
- **Reconnecting no longer fails with "address already in use".** The abstract
  socket name is fixed, so the bridge now releases any previous listener before
  binding, retries the bind briefly while an old socket is closing, and the
  client drops a stale bridge and port before every new attempt.

## 2.2.0 – 2026-11-11

### Fixed — safety of tag writes
- **A restore can no longer report an unverified write as a success.** A block
  whose read-back is missing or different is `FAILED` with a verification note,
  on both MIFARE Classic and Ultralight/NTAG, and the sector trailer is
  confirmed by reading it back when the re-authentication right after the write
  does not answer. A restore that cannot be verified is shown as partial.
- **MIFARE Classic 4K restore uses the sixteen-block access layout.** The
  access-group index is computed from the real sector size, so blocks 5-14 of a
  large sector no longer inherit the trailer group's Key B requirement.
- **Change UID is rolled back when a page write fails.** The pages already
  written are restored from the copy read at the start; when that fails too, the
  app says the card is inconsistent.
- **Ultralight configuration is written only after the password took effect.**
  A refused password write no longer leaves AUTH0/PROT set with a password that
  does not match the dump.
- **A card taken away mid-operation is reported as such**, and the restore stops
  instead of sending commands to a card that is gone.
- **A restore stops when the screen is left or the app goes to the background**
  and reports "restore interrupted".
- **The "Recent" list and the result re-run ask for confirmation again**: the
  destructive-command policy is computed from the command text.
- **The dump editor never overwrites a dump in place.** If the atomic rename is
  not supported, a plain rename is used; a failure leaves the original file
  untouched.

### Fixed — connection and console stability
- **One native command at a time, enforced by a mutex.** A USB detach or a
  Bluetooth drop no longer clears the busy flag while the previous native call
  is still running; if the call does not answer the abort within eight seconds
  the UI is re-enabled but no second command can start until a reconnect.
- **Lost links are reported by the transport itself.** A BLE GATT disconnect
  and a socket pump failure now tear the session down and unblock the console
  instead of leaving a command waiting forever.
- **Python scripts can be stopped between statements**, including `while True`
  loops, and modules loaded by one script no longer leak into the next run.
- **USB reads back off on controller errors** and never request less than one
  packet from the bulk endpoint, so single-byte reads cannot drop the rest of a
  packet.
- **BLE**: a failed GATT connection is closed (no leaked client), `open()` is
  cancellable, the GATT callback never blocks on a full buffer, and a buffer
  overflow is reported instead of silently corrupting the stream.
- **Bluetooth Classic**: cancelling a connection attempt no longer swallows the
  cancellation and retries.
- **Client resources install with a staged swap**: files added by the user
  survive a version bump, and a failed copy leaves the previous tree intact.
- Console output is appended under a lock and the auto-scroll follows a
  monotonic counter, so long sessions keep scrolling.
- The command history is persisted and survives a restart.
- Error messages are delivered through a buffered channel: an error raised
  while the screen is being recreated is no longer lost.

### Fixed — NFC inspector
- **DESFire plain-communication files are read again**: the response CMAC is
  verified only in MACed mode, and a short response in MACed mode is an error.
- DESFire record reads are capped, so a card cannot make the app allocate an
  unbounded buffer.
- **NDEF**: lengths and offsets are validated before slicing, and the nesting
  depth limit actually applies to nested smart posters.
- A tag lost during the ISO-DEP application probe is reported instead of
  producing an identity from partial data.
- A DESFire identity requires the DESFire hardware type, not just a successful
  `GetVersion`.
- eMRTD: PACE is detected from the full id-PACE OID and the whole
  `EF.CardAccess` is read.
- ISO 15693 block numbers are capped at 255 instead of wrapping to the wrong
  address (extended commands are not implemented yet).

### Fixed — updater, files and settings
- **An update without a SHA-256 digest is refused**, the download URL must be
  HTTPS on a GitHub host, and the APK size is checked against the release.
- **The downloaded APK is verified before install**: package id, a higher
  version code and the same signing certificate as the installed app.
- GitHub rate limits are reported with a wait time, a cancelled download closes
  its socket, and stale downloads are deleted.
- File imports are created exclusively (no name race), capped at 64 MB, and a
  failed copy leaves no partial file.
- A script import never overwrites a script shipped with the client.
- Restoring a settings backup is capped in size and the Bluetooth address must
  look like a MAC address.
- Dialogs and pickers survive a rotation (export, delete, run script).

### Added
- **Backup on request** in the restore preview: reads the card and saves a dump
  without writing anything.
- The DESFire and Plus key fields are masked, file and script rows have
  accessible labels, and copying a very large console excerpt falls back to the
  share sheet instead of failing.

### Changed — build and quality
- Release builds run R8 (shrinking + resource shrinking) with keep rules for
  JNI and Chaquopy; CI builds a release APK on every push so a missing keep rule
  fails before a tag.
- Unit tests no longer get silent default values from Android APIs
  (`isReturnDefaultValues = false`).
- The native build is incremental again: the CMake build directory is no longer
  deleted on every run.
- Italian and English string resources are at parity (918 keys each).
- `assembleRelease` fails when the APK would be unsigned or would miss
  `libpm3android.so`/`assets/`: a compile-only build can no longer be mistaken
  for a release (CI passes `-PallowIncompleteRelease=true` for its R8 check).
- README: a MIFARE Classic dump keeps the proven sector keys in its trailers
  (and writes the matching `-key.bin`); the previous text claimed keys never
  reach the disk.

## 2.0.0 – 2026-11-05

### Highlights
- Long PM3 commands and Python scripts now keep running when the app is in
  the background, with a notification **Stop** action.
- The PM3 tool catalog covers ISO 15693, iCLASS, DESFire, LF search, antenna
  tuning and NDEF reads; writes and destructive commands require confirmation.
- Tag reads show a structured UID/ATQA/SAK/type card above the console, while
  the raw output stays one tap away.
- Every 1.x feature is retained: NFC toolkit, Bluetooth, Python, dump editor,
  scripts and in-app updates. The package id is unchanged, so 1.x installs
  update in place.

### Added
- Foreground operation service for native commands and Python scripts:
  - starts only while a long command is running and stops as soon as it ends;
  - notification Stop interrupts native loops and Python scripts;
  - Android 13+ asks for the notification permission on the first long
    command instead of at launch.
- Expanded PM3 tool catalog:
  - LF: `lf search`, `lf t55xx info`;
  - HF: `hw tune`, `hf mfu ndefread`;
  - ISO 15693: `hf 15 info`, `hf 15 reader`, `hf 15 dump`;
  - iCLASS/Picopass: `hf iclass info`, `hf iclass dump`;
  - DESFire: `hf mfdes info`.
- `DangerLevel` policy and confirmation dialogs for writes (`hf mfu restore`,
  `hf mfu incr`) and destructive operations (`countertear`, counter reset).
- Structured result cards parsed from client output (UID, ATQA, SAK, type,
  modulation, chip/version fields) with re-read and raw-output views.
- Pure-JVM tests for the command catalog, command composition/validation and
  the result parser.
- `-PskipNative=true` and `-PskipSync=true` Gradle flags for fast local
  Kotlin-only checks once the native library and assets have been built.

### Changed
- Version `2.0.0` (`versionCode` 20000). The application id remains
  `com.farmacia.pm3android` and the signing key is unchanged.
- The tool catalog is now Compose-free and unit-tested, so dangerous commands
  cannot silently lose their confirmation policy.

### Fixed
- The notification Stop action now sets both the native interrupt flag and the
  cooperative Python stop flag; stopping from the notification no longer
  leaves a Python script running.
- Foreground-service shutdown uses `stopService`/`stopForeground`, avoiding the
  background-service restrictions that affect `startService()`.

### Release
- Version `2.0.0` (`versionCode` 20000), built against the pinned Proxmark3
  submodule.

## 1.1.1 – 2026-10-31

### Highlights
- Console output now appears while commands and scripts are still running.
- A running script or command can be stopped with the Stop button or the
  keyboard Send action.
- The empty gap above the keyboard in the Console is gone.

### Added
- Live streaming of console output for native commands, Lua scripts and
  Python scripts.
- Cooperative Stop in the Console: while busy, the Send button becomes Stop.
  Long commands poll an interrupt flag, Lua scripts use a debug hook, and
  Python scripts check for a stop between statements.

### Fixed
- Double bottom inset in the Console: `imePadding()` no longer adds the IME
  height that the navigation bar already reserves.
- Lua `core.console(cmd, true)` capture is no longer emptied by the streaming
  drain; grabber access is serialised with a mutex.
- Multibyte UTF-8 characters split across two stream drains are no longer
  dropped.

### Changed
- English is now the default resource language: devices set to a language the
  app does not ship (Arabic, Russian, ...) fall back to English instead of
  Italian. Italian stays available in `values-it/`.
- The Console input stays editable while a command runs, so the IME Send
  action can request a stop.
- Proxmark3 client sources are patched at build time from
  `patches/pm3-console.patch`.

### Release
- Version `1.1.1` (`versionCode` 16), built against the pinned Proxmark3
  submodule.

## 1.1.0 – 2026-10-31

### Highlights
- Bluetooth: RDV4 BlueShark (SPP) and Proxmark5 BWM (BLE).
- New NFC tools.

### Added
- Bluetooth transports for the in-process Proxmark3 client, selected from the
  **Device** tab next to USB:
  - RDV4 BlueShark over Bluetooth Classic SPP (`PM3_RDV4.0`, PIN `1234`).
  - Proxmark5 BWM over BLE (service `0xAE86`, characteristic `0xAE88`).
  - One unified device list: bonded Classic units and BLE scan results with
    `SPP`/`BLE` badges, RSSI and one remembered device.
  - Active scanning (Classic discovery plus BLE scan), manual connect, and a
    transport-aware status pill and diagnostics.
- Runtime Bluetooth permission flow (`BLUETOOTH_SCAN`/`BLUETOOTH_CONNECT` on
  Android 12+, location on older releases).
- **Change UID** tool in the NFC tab for MIFARE Classic 1K/4K (4- and 7-byte
  UID) and Ultralight EV1 magic cards:
  - Gen2/CUID through a normal block-0 write, Gen3/APDU through
    `90 F0 CC CC 10` or `90 FB CC CC 07`, Ultralight EV1 DirectWrite through
    pages 0–2.
  - Editable sector-0 key (default `FFFFFFFFFFFF`), UID length checked
    against the presented card, SAK/ATQA/manufacturer/internal/lock bytes
    preserved and BCC recomputed.
  - Irreversible-write confirmation and read-back verification where the card
    allows it. Gen1a/Gen1b/backdoor cards report that Proxmark3 is required.

### Changed
- `android.hardware.usb.host` is no longer required, so Bluetooth-only phones
  can install the app.
- A USB detach only aborts a USB connection; a Bluetooth ACL drop or the
  adapter turning off only aborts the Bluetooth link.
- `hw connect bt:`/`ble:` in the Console is rejected with an explanation,
  because the embedded client is still built without BlueZ.
- The Device screen title is now **Proxmark3/5**, without the transport icon,
  and USB/Bluetooth use the same button style and size as Connect/Disconnect.
- Launcher icon replaced with the new `RFIDtools` artwork (tighter crop,
  black adaptive background, legacy PNG fallbacks for every density).
- **Buy me a coffee** button with the PayPal icon added to Info → Links.

### Release
- Version `1.1.0` (`versionCode` 15), built against the pinned Proxmark3
  submodule.

## 1.0.3 – 2026-10-30

### Fixed
- EV1 counter writes now send the six-byte `INCREMENT_CNT` frame used by
  the reference Android app and the Proxmark3. The previous five-byte frame
  was rejected with `TagLostException`, so the UI reported “tag allontanato”
  even with the tag in place.
- `READ_TEARING` is best-effort: tags or clones that do not answer it no
  longer block the increment, and the result carries the tearing-unknown
  warning instead.
- Counter labels are **0, 1, 2** everywhere, matching the protocol index.
- Classic value-block detection now matches the Proxmark3 `mfc_value`
  check: the address field only has to be internally consistent, not equal
  to the absolute block number. This exposes RicaricaMi/En1545 counters and
  other transit cards that use a relative or slot address.
- Blocks whose trailer was not read, or whose access bits are invalid, are
  listed with the operations disabled instead of being silently hidden.
- Added a RicaricaMi hint (counters in sectors 2–5, blocks 0/1, sector 5
  blocks 1/2) and a warning that the En1545 hash is not recomputed.
- Clearer NFC errors: the failure now names the phase (version, counter
  read, increment, verification) instead of always blaming tag movement.

### Changed
- **Credit and rides** is now called **Credit** in the NFC home, the tag
  inspector, the tool, the dialogs and the documentation.
- Added a **Use FFFFFFFF** shortcut for protected EV1 counters.

### Release
- Version `1.0.3` (`versionCode` 14), built against the pinned Proxmark3
  submodule.

## 1.0.2 – 2026-10-30

### Added
- NFC **Set counter**: choose a MIFARE Ultralight EV1 counter (1–3) and an
  absolute target, then present the tag once. The tool authenticates with the
  optional password, reads the current value and tearing flag, computes the
  delta, sends INCREMENT_CNT and verifies the read-back. A target below the
  current value is refused, because EV1 counters cannot be reset from the phone.
- NFC **Credit and rides**: scan a MIFARE Classic with a key file, choose a
  standard value block and increment or decrement it. The first tap scans, the
  second applies INCREMENT/DECREMENT + TRANSFER and verifies the new value. The
  access bits are enforced (`000` either key, `001` decrement only, `110` Key B)
  and the tool never rewrites the block with a raw WRITE.
- Both tools are reachable from the NFC home and from the tag read result, where
  the compatible card family gets a **Write to tag** card even when the keyless
  read was incomplete.

### Changed
- The NFC home now has five tiles: **Read tag**, **Restore tag**, **APDU console**,
  **Set counter** and **Credit and rides**.
- Restore notes now point to the explicit counter tool instead of saying that
  EV1 counters are never touched.

### Tests
- Added JVM tests for the EV1 counter command sequence (delta, password,
  tearing, read-back, NTAG refusal) and for Classic value blocks (layout, ACL
  matrix, 4K access groups, changed value, transfer verification).

### Release
- Version `1.0.2` (`versionCode` 13), built against the pinned Proxmark3
  submodule.

## 1.0.1 – 2026-10-30

### Changed
- The NFC home now has three equal tiles — **Read tag**, **Restore tag** and
  **APDU console** — and the "How it works" card is gone.
- **Read tag** is one action: it identifies the tag and reads its memory in the
  same field, then offers **Save dump** without presenting the tag again. The
  full read with a key file or a password stays reachable as **Open full read**
  from an incomplete or failed read.
- A short restore note under the dump states the caveat per family: Ultralight
  EV1 counters are not restored, MIFARE Classic needs the sector keys, my-d move
  lean page 03 (OTP/CC) cannot be rewritten.
- Info: the build row now reads `Release / M35MAR RFIDtools` and the client
  folders list includes `$HOME/.proxmark3/pyscripts`.

### Fixed
- ATQA was assembled as `raw[0] << 8 | raw[1]`, so Android's `44 00` became
  `0x4400` and the Infineon my-d move lean was labelled "NFC Forum Type 2 (page
  memory)". The value is now little-endian (`0x0044`), both byte orders are
  accepted and the memory size is used as a fallback.
- my-d move lean can now save a dump: a 56-byte `hf mfu` header plus the raw
  pages, with PACK and password left as read. The file opens in the Data viewer;
  the phone refuses to restore it with a clear message, since page 03 is OTP.

## 1.0.0 – 2026-10-30

### Added
- Page-addressed memory over raw NfcA: when GET_VERSION does not answer and
  Android exposes no MifareUltralight (the Infineon SLE66R01L found on transport
  tickets), the inspector reads the memory with the 4-block command `0x30` and
  names the card from what it read: `my-d move lean (SLE66R01L)` at 16 blocks,
  `my-d move (SLE66R01P)` at 38. Capability container and NDEF are parsed from
  the same read.
- Memory table in the inspector: row number, hex bytes and ASCII, with the full
  memory one tap away. It covers the page memory above and the blocks of a
  MIFARE Classic read.
- Explicit dump save: reading the memory no longer writes a file. **Read
  memory** shows the result and **Save dump** opens a dialog with an editable
  name, `.bin` added automatically, invalid names rejected and collisions
  suffixed.

### Fixed
- Dumps saved from the inspector keep the `.bin` extension.
- The seven-byte UID note no longer claims that the memory is unreadable.

## 0.9.0 – 2026-10-29

### Added
- **Identifica tag** now reaches every practical tag family, not only the
  MIFARE basics: MIFARE Plus levels 1–3, DESFire EV1/EV2/EV3, Calypso/BNEVT,
  ISO 15693, FeliCa and generic ISO-DEP applications (EMV payment cards, NDEF
  Type 4, CIPURSE, PIV).
- MIFARE Plus identification with the native three-frame GET_VERSION, the
  hardware/software versions, the storage size and the security level inferred
  from the SAK, with a clear note when level 2 or 3 still needs AES keys.
- DESFire keyless metadata: PICC free memory, key settings and key count, every
  application with its DF name, key settings, file ids, ISO file ids and the
  settings of each file (type, size, record geometry, access rights, value
  limits). Locked levels are marked instead of hiding the application.
- DESFire authenticated read: enter a 16-byte AES key and a key number, present
  the tag again and the app runs the EV1 AES handshake, derives the session key
  and reads standard, backup, record and value files in plain or MACed
  communication mode. The key stays in memory only for the read; enciphered
  files are marked as not read.
- MIFARE Plus SL3 authenticated sector read: enter the sector AES key and the
  sector (key A or B), present the tag again and the app runs the native
  `0x70`/`0x72` handshake, derives Kenc/Kmac, MACs the `0x30` read and decrypts
  the blocks. The key number is derived from the sector (`0x4000 + sector × 2`),
  the key stays in memory and the blocks appear in the card and in the report.
- Calypso/BNEVT support: curated AID and RID table (including `A000000291` and
  the Setra `A000000404` family), SELECT with CLA `0x94`/`0x00` fallback, FCI
  parsing (DF name, serial, seven startup bytes) and the keyless ICC
  manufacturing record (serial, country, manufacturer, date, check byte).
- Calypso keyless ticketing environment (SFI `0x07`, with the `0x2000`/`0x2001`
  file fallback): environment version, 24-bit network identifier and raw record.
  The secure session itself is not implemented: it requires a Calypso SAM and
  the licensed Calypso specification, so the app states this in the card.
- Calypso free files: events log (SFI `0x08`), contracts (`0x09`), counters
  (`0x19`), special events (`0x1D`) and contract list (`0x1E`) are read one
  record at a time and stop at the first record the card refuses. Counters are
  decoded as 24-bit big-endian values; the records appear in the card and in the
  text report.
- ISO 15693 details (display-order UID, DSFID, AFI, first block) and FeliCa
  details (IDm, PMm, manufacturer, system code).
- **HF probe registry**: the inspector now runs one probe per technology behind a
  small extension interface (`HfProbe`), so a new family is added with a probe and
  not with a change to the Compose screen. ISO-DEP probes are ordered from the
  technology Android discovered (Calypso first on ISO 14443-B, DESFire first
  everywhere else).
- **eMRTD / eID**: the ICAO 9303 application, the German eID and the Italian CIE
  are selected; EF.CardAccess is read to report PACE and GET CHALLENGE reports
  whether BAC is still enabled. The card states that DG1..DG16 need the MRZ or
  the PACE password and that DG2/DG3 are biometric data.
- **ISO 15693**: GET SYSTEM INFO with manufacturer, DSFID, AFI, block count and
  size, IC reference; first block and Type 5 NDEF. NXP ICODE, ST25, Infineon
  SLE66R/my-d and EM Microelectronic are named from the UID manufacturer code.
- **FeliCa / ISO 18092**: Request Response (PMm), Request System Code and the
  Type 3 NDEF service, with a note that NFC-DEP peer-to-peer is not exposed by
  Android.
- **ISO-DEP fallback**: ATS and historical bytes, EMV/PPSE, NDEF Type 4 and a
  generic AID scan, plus SmartMX/CIPURSE/PIV naming and the APDU-only note.
- **NDEF Type 4 and Type 5** are decoded with the same parser as Type 2, and
  DESFire cards with an NDEF application report both the filesystem and the
  message.
- **APDU console** in the NFC tab: an ISO-DEP overlay that keeps the connection
  open, parses hexadecimal commands, drains `61xx`/`6Cxx` and shows the response
  with the ISO 7816 status word description.
- New inspector cards and text-report sections for eMRTD, ISO-DEP, generic probe
  details and the command log, with Italian and English strings.
- New cards in the inspector and new sections in the text report for Plus,
  Calypso, ISO 15693, FeliCa and ISO-DEP applications, with Italian and English
  strings and new notes for the keyed and ISO 14443-B cases.

### Changed
- DESFire application ids are decoded in the card byte order (least significant
  byte first), so the ids shown match `hf mfdes` and the NXP documentation.
- Version `0.9.0` (`versionCode` 10).

## 0.8.0 — 2026-10-28

### Added
- **Identifica tag** in the **NFC** tab: a read-only overlay that identifies the
  tag in the hand with the phone's reader and shows everything it can learn
  without keys. Identification prefers GET_VERSION, then the Android tech list,
  then SAK, and labels the result as confirmed, likely or uncertain. Covers
  MIFARE Classic 1K/2K/4K, Ultralight, NTAG and EV1, Plus, DESFire, ISO 15693
  and FeliCa, including 4-byte and 7-byte UIDs and common clones.
- DESFire summary from the free commands: generation, software version, memory
  size and application IDs.
- Content of the memory once read: MAD1/MAD2 directory with CRC check and AID
  names, NDEF records (text, URI, MIME, external, smart poster), sector roles,
  access bits decoded with the NXP tables, value blocks, Type 2 capability
  container and NTAG counters.
- Dump from the inspector using the factory keys. The `.bin` and its
  `hf-mf-<UID>-key.bin` are written only when the read is complete, matching
  `hf mf dump`; an incomplete read keeps the readable content on screen and
  offers the full read flow for key files and passwords.
- Text report (`<base>-report.txt`) available as soon as the identity is known,
  with identity, notes, GET_VERSION/DESFire data, MAD, NDEF and the sector
  table. A new **Report** filter in **Data** lists these files.

### Changed
- **Data** filters gain **Report**; key `.txt` files stay under **Other**.
- Version `0.8.0` (`versionCode` 9).

## 0.7.0 — 2026-10-28

### Added
- In-app updater: the app checks the latest GitHub release at startup and shows
  a dialog when a newer version exists. **Info → Links** also has a **Check for
  updates** button with release notes, a download progress bar and an **Install
  now** action that opens the system package installer. Downloads are verified
  with the GitHub asset SHA-256 digest when it is available.
- **Check for updates on startup** setting, on by default. A dismissed version
  is not shown again until a newer one is published.
- Dedicated **NFC** tab for the phone's NFC reader, with reader status, a tag
  read action, a dump picker for writing, and a short how-to. It works without
  a Proxmark3 and does not show PM3-disconnected warnings.
- **Device** now has two sub-tabs: **Device** (USB status and diagnostics) and
  **PM3 tools** (the curated command sections and custom scripts).
- Unit tests for the release parser: version comparison, asset selection,
  prerelease rejection and debug/release channel separation.

### Changed
- The app is now named **RFIDtools** (launcher label and UI). The package id is
  unchanged, so existing data is preserved.
- Bottom navigation is now **Device · Console · NFC · Data · Info**. The old
  **Tools** tab has been removed and its contents moved to **Device → PM3
  tools**.
- The top bar no longer duplicates a global refresh action; each screen owns
  its refresh. The **Info** tab shows a badge when an update is available.
- Consistent card spacing and section order across screens.
- CI now builds a signed release APK on tags, checks that the tag equals
  `versionName`, and publishes only `pm3-release.apk`. Debug APKs remain CI
  artifacts and are no longer attached to GitHub releases.
- Version `0.7.0` (`versionCode` 8).

### Security
- Added `INTERNET` (update check and APK download only) and
  `REQUEST_INSTALL_PACKAGES` (system installer) permissions.
- Release builds are signed with the new stable RFIDtools keystore. Keep
  `release.jks` and `keystore.properties` backed up: losing them prevents
  in-place updates.

## 0.6.0 — 2026-10-28

### Added
- In-app editor for `.bin` dumps in the **Data** tab: tap a MIFARE Classic
  block or an Ultralight/NTAG page to view and edit its hex bytes, jump to a
  row, discard changes and save in place. Every row also shows its ASCII
  rendering and decoded details (block 0, sector trailer with access
  conditions, value blocks, Ultralight lock/OTP/configuration pages), both in
  the list and in the edit dialog. Rows a restore never writes (UID, lock
  bits, OTP, configuration area) are flagged.
- Phone-NFC dump of MIFARE Classic: pick the `hf-mf-<UID>-key.bin` file written
  by `hf mf autopwn`, or any `.bin`/`.txt` key file already in the **Data**
  tab. Every key is tried as Key A and as Key B on every sector, so cards whose
  sectors do not share one key are read completely, and the read is
  re-authenticated with Key B when a block requires it. With a file selected
  only its keys are tried; the factory `FFFFFFFFFFFF` key is used only without
  a file. An incomplete read is an error and nothing is saved. The dump is
  saved as `hf-mf-<UID>-dump.bin` with the proven keys in the sector trailers
  and the sibling `hf-mf-<UID>-key.bin`.
- The key file can be imported from phone storage with **Choose from storage**;
  the document is copied into the **Data** tab folder and only `.bin`/`.txt`
  files are accepted.

### Fixed
- Phone-NFC MIFARE Classic restore could write a partial dump: it now runs a
  blocking pre-check that opens every sector and verifies every differing block
  is writable. Missing keys or an unreadable sector stop the restore before the
  first write, and a dump of a different size than the tag is refused.
- The Classic reader no longer falls back to the factory key when a key file is
  selected, so a wrong file fails instead of silently reading the transport
  configuration.
- Phone-NFC MIFARE Classic restore left data blocks untouched when their access
  condition required Key B (`011`/`100`/`110`): the restorer kept a single Key A
  session and lost the key type. It now tracks a typed session, re-authenticates
  with Key B where needed, writes the trailer with the key its current access
  conditions require and retries each write once before reporting a failure.
- A block still read-only during a restore is repaired automatically: the
  sector trailer from the dump is written first and the failed blocks are
  retried, instead of being reported as unwritable.
- The hex bytes of a dump block or page were blank in the editor and in the
  edit dialog: `toHexSpaced()` looped over the empty `StringBuilder` instead of
  the byte array, so it always returned an empty string.
- Dumping a MIFARE Classic over phone NFC failed with `GET_version` because
  the reader treated every tag as Ultralight; the tag technology now decides
  between the Classic and the Ultralight reader.

### Changed
- The phone-NFC Classic restore has a single **Key file** field: no dictionary
  and no manual key entry. The key file only authenticates the destination
  tag; keys and access bits written into the sector trailers always come from
  the dump.
- The phone-NFC options are always visible, without an expand step.
- The phone-NFC restore no longer writes a `*-pre-restore.bin` copy next to the
  dump.
- Version `0.6.0` (`versionCode` 7), built against the Proxmark3 submodule
  `61ede21`.

## 0.5.1 — 2026-10-26

### Added
- One-tap `hf mf autopwn` command in **Tools → HF — MIFARE Classic**.

### Changed
- Removed the generic **HF — MIFARE Ultralight** Tools section; MIFARE
  Ultralight Ev1 tooling remains available.
- Version `0.5.1` (`versionCode` 6).

## 0.5.0 — 2026-10-26

### Added
- Custom script manager in **Tools**: import, run with arguments and delete
  `.lua`, `.cmd` and `.py` files. User scripts survive client-resource resets.
- Embedded CPython 3.14 runtime via Chaquopy for Python scripts. A `pm3`
  compatibility shim forwards `console()` calls to the in-process native
  client, so Python does not need Termux, a shell or an external process.
- Upstream `pyscripts` are packaged and installed with the other client
  resources. Python commands typed as `script run name.py ...` are routed to
  the embedded runtime.
- Unit tests for script-name validation and language detection.

### Changed
- Version `0.5.0` (`versionCode` 5).
- CI installs Python 3.14 for the Chaquopy build and release notes identify the
  Python support as experimental.
- Debug APK size increases because it now contains CPython and the Python
  standard library; native libraries are still 16 KB page aligned.

### Notes
- Python support is an MVP. Scripts which depend on the SWIG `_pm3` object API,
  non-bundled pip packages, audio/graphics libraries or interactive stdin may
  fail. Lua and Cmd remain the most compatible scripting options.
- Imported scripts execute with the app's permissions; only run trusted code.

## 0.4.0 — 2026-10-26

### Fixed
- Correct USB vendor ID in the device filter (0x9AC4, decimal 39620). Plugging
  in a PM3 now offers the app automatically.
- First connection no longer copies client resources on the main thread.
- USB permission requests time out instead of leaving the app in `CONNECTING`.
- Bridge/port cleanup when the native client fails to open.
- USB reader loop now stops on port close or device detach.
- ViewModel tears down the native/USB connection when it is cleared.
- Files screen no longer lists or deletes client resources.
- Edge-to-edge and IME handling for Android 15+.
- Selected tab is restored after rotation instead of jumping back to Device.

### Added
- Material 3 theme with light/dark/system modes and dynamic colours.
- Adaptive launcher icon and Android 12+ splash screen.
- Italian and English string resources.
- Top bar with live connection status and refresh action.
- USB hotplug/detach handling.
- USB descriptor and diagnostics cards with copy/share.
- Console command history, copy/share, follow mode, clear confirmation and
  configurable font size.
- Files filters, SAF import/export, delete confirmation and protected client
  resources.
- Searchable, collapsible Tools sections, localized command/parameter labels and
  recent commands.
- Info/settings screen with version, build, commits, licence, links, backup and
  restore of app settings, client-resource reset and install status.
- Unit tests for the file visibility/category rules.
- GitHub Actions CI, with a debug APK artifact and automatic GitHub Release
  publication when a version tag is pushed.
- Optional release signing via `keystore.properties`.
- 16 KB page-size linker option and pinned NDK/CMake versions.
- Complete `README` refresh with install, hardware, build, privacy and
  troubleshooting documentation.

### Changed
- Compile/target SDK 37, AndroidX/Compose dependency refresh, version
  `0.4.0` (`versionCode` 4).
- `minSdk` stays 26 (Android 8+), ABI remains arm64-v8a.
