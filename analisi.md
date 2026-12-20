# Analisi RFIDtools — Audit Verificato di Sicurezza, Qualità e Piano di Correzione (v2.5.0)

**Data:** 2026-12-20  
**Revisione:** v9 — Piano completo 7/7 completato e verificato (Step 7: staging native isolato in `core/pm3/build/pm3-src/`, `third_party/proxmark3` pulito, `C_VISIBILITY_PRESET hidden` con `JNI_OnLoad` esportato, 16 KB ELF verificati, CI GitHub Actions blindata con SHA pin, job release separato, check parità `strings.xml` e 16 KB).  
**Ambito:** Modulo `:core:pm3`, layer JNI C/C++, patch Proxmark3, script di build, CI GitHub Actions, motore Phone NFC / HCE, updater e UI Jetpack Compose.

> **REGOLA OBBLIGATORIA DI AVANZAMENTO (WORKFLOW RULE):**  
> Al termine di **ogni singolo Step** (dopo aver passato tutti i gate Gradle verdi), è **obbligatorio aggiornare `analisi.md` prima di passare allo Step successivo**:
> 1. Spuntare lo Step nella tabella di avanzamento qui sotto con data ed esito dei gate.
> 2. Marcare come **`✅ RISOLTO (Step N)`** tutti i finding chiusi nella Sezione 3 e aggiornare la tabella in Sezione 1.
> 3. Annotare file modificati, nuovi test JVM aggiunti ed eventuali scoperte/nuovi finding emersi durante l'implementazione.
> 4. Non dichiarare mai uno Step chiuso se anche un solo gate (`testDebugUnitTest`, `lintDebug`, `assembleRelease` R8 — più `assembleDebug` nativo quando si tocca C/JNI) non è passato al 100%.

### Registro Avanzamento Piano
- [x] **Step 1** — Scritture NFC sicure & Guardie Back/Updater (`P0-01`, `P0-02`, `P0-03`, `P1-06`, `P1-07`, `P1-08`) — **COMPLETATO (2026-12-15)** · Gate: `testDebugUnitTest` ✅ · `lintDebug` ✅ · `assembleRelease` R8 ✅
- [x] **Step 2** — Deadlock JNI, Race C/C++ e Python Runner (`P1-01`, `P2-01`, `P2-02`, `P2-09`, `P3-01`, `P3-02` JNI/`.cmd`) — **COMPLETATO (2026-12-20)** · Gate: `buildPm3Native` ✅ · `testDebugUnitTest` ✅ · `lintDebug` ✅ · `assembleRelease` R8 ✅
- [x] **Step 3** — Hardening Trasporti PM3 & Gate Concorrenza ViewModel (`P1-03`, `P1-04`, `P1-05`, `P1-09`, `P2-08`, `P2-10`, `P2-11`, `P3-05` Kotlin) — **COMPLETATO (2026-12-20)** · Gate: `testDebugUnitTest` ✅ · `lintDebug` ✅ · `assembleRelease` R8 ✅
- [x] **Step 4** — Correttezza Protocolli NFC & Test Crittografici (`P2-03`, `P2-04`, `P2-05`, `P2-06`, `P2-07`, `P2-19` NFC, `P3-04`) — **COMPLETATO (2026-12-20)** · Gate: `testDebugUnitTest` (363 test) ✅ · `lintDebug` ✅ · `assembleRelease` R8 ✅
- [x] **Step 5** — Storage, `FileProvider`, Updater Hardening & Localizzazione (`P2-12`, `P2-13`, `P2-14`, `P2-15`, `P2-19` updater/storage, `P2-20`) — **COMPLETATO (2026-12-20)** · Gate: `testDebugUnitTest` (372 test) ✅ · `lintDebug` ✅ · `assembleRelease` R8 ✅ · Parità `strings.xml` (1114/1114) ✅
- [x] **Step 6** — Decomposizione `Pm3ViewModel` & Ottimizzazione Compose UI (`P2-17`, `P2-18`, `P2-19` gate/console) — **COMPLETATO (2026-12-20)** · Gate: `testDebugUnitTest` (375 test) ✅ · `lintDebug` ✅ · `assembleRelease` R8 ✅
- [x] **Step 7** — Build Native Isolata, Hardening CI & Pulizia Finale (`P1-02`, `P2-16`, `P2-21`, `P3-02`, `P3-03`, `P3-05` CMake) — **COMPLETATO (2026-12-20)** · Gate: `buildPm3Native` (22 MB, 16 KB ELF, `JNI_OnLoad`) ✅ · `testDebugUnitTest` (375 test) ✅ · `lintDebug` ✅ · `assembleDebug` ✅ · `assembleRelease` R8 ✅

---

# 1. Executive Summary & Stato dell'Audit Precedente (`2026-11`)

La base di RFIDtools è solida: i fix di novembre 2026 sul nucleo di restore Classic/Ultralight, sull'updater e sulla console sono realmente presenti nel codice. Dopo lo **Step 1 (2026-12-15)** tutti i **P0 critici sulle scritture NFC** (`Type2PasswordTool`, `MfuRestorer`, `MagicUidAndroid`), `NdefFormatable`, `ApkInstaller` e i `BackHandler` di tutti gli 8 overlay NFC risultano chiusi e coperti da test JVM (**39 file di test / 357 test `@Test`**, parità **1026 EN / 1026 IT**).

Restano aperti gli step su JNI/C (`P1-01`), trasporti PM3/BLE/USB, concorrenza `Pm3ViewModel`, protocolli DESFire/Classic/ISO 15693, storage/updater hardening, Compose UI e CI/build native.

| Area audit `2026-11` | Stato verificato | Evidenza reale nel codice |
| --- | --- | --- |
| Scritture tag verificate, trailer, 4K, rollback UID | **Risolto nel codice** | **Step 1 + 4 ✅:** chiusi `Type2PasswordTool`, `MfuRestorer`, `MagicUidAndroid`, `NdefFormatable`, verifica access bit + Key B (`MfcAccess.isKeyBReadable`) in `MfcRestorer`/`MfcFormatter` e report parziale su `TagLost` |
| Editor dump, backup, abort su pausa | **Risolto nel codice** | **Step 1 ✅:** `BackHandler(enabled = true)` applicato e corretto su tutti gli 8 overlay NFC; resta validazione su hardware reale |
| Mutex nativo, busy flag, grace abort | **Risolto nel codice** | **Step 2 + 3 ✅:** `nativeResetStop()` una sola volta in `submitWork()`; `Stop`/`Disconnect` abortiscono anche `CONNECTING` tramite `client.cancelConnect()` + timeout SPP 10s |
| Perdita link BLE, socket, USB, cleanup Kotlin | **Risolto nel codice** | **Step 3 ✅:** `BleByteStream.offer()` sveglia `read()` con `IOException`; `Pm3Client` atomico su `stateLock` + `userClosing` separato + I/O su `Dispatchers.IO`; `AtomicBoolean` su bridge/BLE; `UsbCdc` receiver protetto e `isAttached()` solo su errore |
| `nativeClose` fuori dal Main thread | **Risolto nel codice** | **Step 2 ✅:** risolto deadlock JNI contro Lua `io.read()` (`pm3_user_interrupt_set(true)` + `pm3_input_cancel()` prima di `g_api_lock`) |
| Python stop, `grabbed_output` | **Risolto nel codice** | **Step 2 ✅:** `pm3.py` azzera `_grabbed_output` prima della chiamata; `Pm3PythonRunner` passa sempre un sink con stop hook attivo |
| DESFire base, NDEF, eMRTD, ISO 15693 cap | **Risolto nel codice** | **Step 4 ✅:** chiusi tutti e 4 i gap DESFire legacy (`RndA'`, session key 8-byte Single DES, rifiuto MAC non verificato, re-auth IV recovery in `DesfireReader`), `Iso15693Dumper` random `0xB2` fresco, `PlusSession` lunghezza esatta, `HceEngine` Case 2E `Le` |
| FeliCa Type 3 | **Risolto nel codice** | **Verificato conforme a JIS X 6319-4** (`FelicaProbe.kt:151-156` e `HfProbeTest.kt:558` sono corretti; resta solo validazione su card fisica) |
| Layout UID 7 byte | **Risolto nel codice** | **Step 1 ✅:** rimosso `readBack` sintetico, rollback Ultralight inclusivo con read-back, icona `Warning` se non verificato |
| Updater SHA-256, HTTPS, pacchetto, firma | **Risolto nel codice** | **Step 1 + 5 ✅:** `ApkInstaller` rifiuta `archiveCode <= installedCode` e confronta il `Set<String>` completo dei signer; `UpdateManager` usa redirect manuali (max 5 hop) con allowlist HTTPS GitHub/CDN e cap JSON 1 MB (`UpdateHardeningTest`) |
| Import cap, script, restore impostazioni | **Risolto nel codice** | **Step 5 ✅:** `StreamCopy.copyLimited` condiviso su `Pm3ViewModel` (64 MB), `NfcFileStore` (2 MB) e `Pm3ScriptStore` (2 MB) con cleanup su errore; `NfcDumpSaver` con creazione esclusiva atomica e check canonico anti-traversal (`StorageHardeningTest`) |
| Scope `FileProvider` | **Risolto nel codice** | **Step 5 ✅:** rimosso `<files-path path="" />` da `file_paths.xml`; `FilesScreen` copia i file in `cacheDir/shared/` via `stageFileForShare()` su `Dispatchers.IO` con pruning file obsoleti |
| `prepare-pm3.sh` in-place | **Risolto nel codice** | **Step 7 ✅:** staging pulito in `core/pm3/build/pm3-src/` con `.prepare-stamp` + verifica marker per ogni file patchato; `third_party/proxmark3` 100% pulito |
| Race grab/close JNI | **Risolto nel codice** | **Step 2 ✅:** `_Atomic bool` C11 in `ui.c` con accessor acquire/release, `g_jni_open` sotto `g_grab_state_lock`, re-entry guard in `native_open()`, `jbyteArray` al posto di `NewStringUTF` |
| R8, CI, parità stringhe | **Risolto nel codice** | **Step 5 + 7 ✅:** 1114/1114 chiavi EN/IT verificate in CI; `permissions: contents: read` globale + job `release` separato; tutte le GitHub Actions pinnate a commit SHA; verifica automatica 16 KB ELF e `JNI_OnLoad` |

### Falsi positivi del primo audit scartati (NON applicare)
- **FeliCa `FelicaProbe.kt:151` (ex P2-05) — FALSO POSITIVO:** nella risposta FeliCa `Read Without Encryption` (`0x07`, JIS X 6319-4 / NFC Forum Type 3) **non esiste `NumServices`**. Il frame è `LEN(0) | 0x07(1) | IDm(2..9) | Status1(10) | Status2(11) | NumBlocks(12) | BlockData(13..)`. Sia `FelicaProbe.kt` sia `HfProbeTest.kt` sono già corretti: spostare gli offset di +1 byte romperebbe FeliCa.
- **`gitCommit()` rompe la Configuration Cache (ex P3-03) — FALSO:** `core/pm3/build.gradle.kts:16-23` usa `providers.exec { ... }`, compatibile con la configuration cache in Gradle 8+. Ciò che rompe davvero la configuration cache sono `gradle.taskGraph.whenReady` (riga 244) e il `doLast` a righe 257–284.
- **R8 smoke in CI gira senza `.so` / asset (ex P3-03) — FALSO:** in `.github/workflows/android.yml:55`, `assembleDebug` gira prima dello step R8 nello stesso job e genera sia `libpm3android.so` sia `assets/`; inoltre R8 analizza solo bytecode DEX.
- **Chaquopy 16 KB come P1 bloccante (ex P1-02) — SOVRASTIMATO (declassato a P3):** il progetto usa già `com.chaquo.python` `17.1.0` + Python `3.14` senza wheel native di terze parti, già compatibili con pagine da 16 KB. Un check ELF in CI resta comunque utile come guardia P3.

---

# 2. Mappa Architetturale & Invarianti Critici

- **Flusso Console / PM3:** `ConsoleScreen` → `Pm3ViewModel.runCommand` (`submitWork` + `execMutex`) → `Pm3Client.exec` → socket UNIX astratto `pm3.android` → `LocalSocketBridge` (2 thread pump) → `UsbCdc` / `BluetoothSpp` / `BleSpp`. Il client C scrive nel grabber; `nativeGrab()` drena in streaming ogni 90 ms; `Pm3OperationService` mantiene vivo il processo in background.
- **Flusso Phone NFC / HCE:** `AndroidTransports` apre la tecnologia NFC (`MifareClassic`, `NfcA`, `NfcV`, `NfcF`, `NfcB`, `IsoDep`). I motori puri Kotlin in `nfc/` e `nfc/inspect/` eseguono lettura, scrittura e verifica; `HceEngine` (`Type4TagEmulator`) è read-only per costruzione e rifiuta `UPDATE BINARY`.

### Invarianti da preservare rigorosamente durante tutte le correzioni
1. **Zero falsi successi su scritture NFC:** ogni scrittura (restore Classic/Ultralight/ISO 15693, password Type 2, cambio UID, NDEF Writer/Formatter, Classic Formatter) deve essere verificata realmente prima di segnalare successo confermato.
2. **Protezione lockout Type 2:** mai scrivere `CFG0`/`CFG1` prima di una `PWD_AUTH(targetPwd)` riuscita con verifica del `PACK` restituito. Mai impostare `CFGLCK`. Tollerare risposta vuota su `0xA2` (stack Android che mangia l'ACK `0x0A`).
3. **Serializzazione nativa:** un solo comando nativo/Python alla volta (`execMutex` + `lifeCycleMutex` + `g_api_lock`).
4. **Main thread libero e cleanup sicuro:** mai chiamare `nativeClose()`, `bridge.start()`, `bridge.stop()` o `usb.open()` sul Main thread; tutti i cleanup in `finally` cancellabili sempre sotto `NonCancellable + Dispatchers.IO`.
5. **JNI UTF-8 sicuro:** mai passare output grezzo non validato a `NewStringUTF` (l'attuale `sanitize_for_jni_utf8` rimpiazza con `?` le sequenze UTF-8 a 4 byte come le emoji e i surrogati invalidi `D800..DFFF`); obiettivo finale: `jbyteArray` + `String(bytes, Charsets.UTF_8)` in Kotlin.
6. **Sicurezza Updater & Storage:** `INTERNET` solo verso GitHub Releases/CDN allowlistati; SHA-256 obbligatorio; stesso `applicationId`, stesso set di certificati di firma, `versionCode` strettamente maggiore (`archiveCode > installedCode`); cap di dimensione su tutti gli import e scope `FileProvider` ristretto.
7. **Localizzazione 100% EN/IT:** zero stringhe hardcoded visibili all'utente (né in Compose né nelle eccezioni); parità 100% tra `values/strings.xml` e `values-it/strings.xml`.
8. **Privacy chiavi:** nessuna chiave nei log diagnostici, nei report esportati o nei crash log (fatta salva la semantica documentata dei trailer Classic e dei file `-key.bin` accanto ai dump).

---

# 3. Registro Verificato dei Finding

## P0 — Critici (rischio lockout/corruzione tag)

### ✅ P0-01 — Password Type 2: rischio lockout permanente su `CFG0` *(RISOLTO — Step 1, 2026-12-15)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/nfc/Type2PasswordTool.kt:159-208` (`apply`, `writePageChecked`)
- **Problema:** `apply()` scrive in sequenza `PACK → PWD → CFG0 → CFG1` senza verificare che la nuova password sia stata davvero accettata dal tag prima di attivare `AUTH0`. Inoltre `tryAuth(targetPwd)` a riga 170 ignora il valore di ritorno e non confronta il `PACK`. Poiché Android spesso assorbe l'ACK `0x0A` di `0xA2` restituendo `ByteArray(0)`, una scrittura `PWD` rifiutata silenziosamente lascia `AUTH0` attivo con la vecchia password.
- **Fix sicuro (compatibile con Android reale):**
  1. **Mantenere** la tolleranza alla risposta vuota in `writePageChecked()` (richiedere rigidamente `0x0A` romperebbe molti telefoni Android).
  2. Dopo aver scritto `PACK` e `PWD`, **prima** di scrivere `CFG0`/`CFG1`, eseguire `PWD_AUTH(targetPwd)` e verificare che la risposta abbia almeno 2 byte **uguali a `targetPack`** (vale sia per `SET_PROTECTION` sia per `REMOVE_PROTECTION`, dato che `PWD_AUTH` risponde anche con `AUTH0 = 0xFF`). Se fallisce, interrompere subito senza toccare `CFG0`/`CFG1`.
  3. Solo dopo `PWD_AUTH` verificata scrivere `CFG0` e `CFG1`, quindi rileggere `CFG0`/`CFG1` per conferma finale (e, in caso di mismatch su `CFG0`/`CFG1`, tentare rollback ai vecchi valori `currentCfg0`/`currentCfg1`).
- **Effort:** M

### ✅ P0-02 — Restore Ultralight: `CFG0`/`CFG1` scritti prima della verifica password *(RISOLTO — Step 1, 2026-12-15)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/nfc/MfuRestorer.kt:162-218` (`restore`)
- **Problema:** `PACK` e `PWD` restano in stato `StepStatus.WRITTEN` (non rientrano in `verifiable`), `CFG0`/`CFG1` vengono scritti prima di provare `PWD_AUTH(dumpPwd)`, e a riga 210 il ritorno di `authenticate(finalPassword)` viene scartato. Se la scrittura `PWD` fallisce silenziosamente su un clone, il tag viene bloccato con una password diversa da quella del dump.
- **Fix:** quando `passwordKnown` è vero e `PWD`/`PACK` vengono scritti, eseguire `authenticate(dumpPwd)` e confrontare i 2 byte di `PACK` restituiti con `dumpPack.copyOf(2)` **prima** di scrivere `CFG0`/`CFG1`. Se fallisce: marcare `PWD`/`PACK` come `FAILED(VERIFY_FAILED)` e impostare `configBlocked = true` (saltando `CFG0`/`CFG1`). Se riesce: promuovere `PWD`/`PACK` a `VERIFIED` e procedere con `CFG0`/`CFG1`.
- **Effort:** M

### ✅ P0-03 — Cambio UID: rollback Ultralight incompleto e `readBack` sintetico su Classic *(RISOLTO — Step 1, 2026-12-15)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/nfc/MagicUidAndroid.kt:175-190`, `:237-268`, `:301-373`; `MagicUidViewModel.kt:204-211`; `ui/nfc/MagicUidScreen.kt:304-350`
- **Problema:**
  1. **Ultralight (`writeUltralight`, righe 301–324, `rollbackPages`, riga 354):** `rollbackPages` riscrive solo `0 until written`. Se la scrittura della pagina `index` (es. pagina 1) va a buon fine sul chip ma l'ACK si perde in RF (`IOException`/`TagLostException`), `written` vale ancora `index`, quindi la pagina appena alterata **non viene ripristinata** (lasciando `BCC0`/`BCC1` incoerenti e potenzialmente rendendo la card illeggibile). Inoltre il rollback non rilegge le pagine 0..2 per confermare il ripristino.
  2. **Classic (`writeClassicApdu`, righe 242 e 266):** quando il read-back non è disponibile (Gen3 4B o 7B `90 FB`), `readBack` viene riempito con i byte pianificati (`block0` / `plan.classicBlock0`) invece di `null`.
  3. **UI (`MagicUidScreen.kt:314-322`):** pur avendo `uid_done_unverified_title`, mostra comunque l'icona `CheckCircle` primaria quando `!result.verified`.
- **Fix:**
  1. Nel rollback Ultralight, riscrivere tutte le pagine da `0` fino a `minOf(failingIndex, pages.lastIndex)` (includendo la pagina che ha fallito), quindi rileggere le pagine `0..2` e confrontarle con `before` prima di restituire `true`.
  2. Su Classic: restituire `readBack = null` quando la lettura post-scrittura non è riuscita; **non** forzare ciecamente `ERROR` (poiché su molte Gen2/Gen3 cambiare l'UID invalida la sessione fino al tap successivo), ma usare uno stato/icona chiara `Warning` (rimuovendo `CheckCircle`) con invito esplicito a riavvicinare la card per la verifica del nuovo UID.
- **Effort:** S

---

## P1 — Alti (deadlock, perdita dati/link, sicurezza, guardia scrittura)

### ✅ P1-01 — Deadlock `native_close()` contro script Lua in attesa di input *(RISOLTO — Step 2, 2026-12-20)*
- **Dove:** `core/pm3/src/main/cpp/pm3_jni.c:164-174` (`native_close`); `patches/pm3-console.patch:355-389` (`pm3_input_cancel`, `pm3_input_read_line`)
- **Problema:** uno script Lua bloccato in `io.read()` (`pm3_input_read_line`) attende su `g_input_cond` **tenendo acquisito `g_api_lock`**. `native_close()` prova a prendere `g_api_lock` senza interrompere l'attesa → deadlock.
- **Nota critica sul fix:** chiamare solo `pm3_input_cancel()` **NON basta**, perché `pm3_input_read_line()` fa `while (!g_input_ready && !g_user_interrupt)` e `pm3_input_cancel()` non imposta `g_user_interrupt` (il thread si risveglia e torna subito in `pthread_cond_wait`).
- **Fix:** in `native_close()`, **prima** di `pthread_mutex_lock(&g_api_lock)`, eseguire `__atomic_store_n(&g_user_interrupt, true, __ATOMIC_RELEASE); pm3_input_cancel();` (e convertire `g_user_interrupt` a `_Atomic bool` con load acquire in `pm3_input_read_line` — vedi `P2-01`).
- **Effort:** S

### ✅ P1-02 — Patch PM3 applicata parzialmente o stale in silenzio *(RISOLTO — Step 7, 2026-12-20)*
- **Dove:** `scripts/prepare-pm3.sh:160-205`
- **Problema:** un solo `grep` su `ui.c` (`grabber_take_copy`) fa saltare tutta `pm3-console.patch` (che tocca 5 file: `cmdscript.c`, `scripting.c`, `ui.c`, `ui.h`, `util.c`). Se `git apply` fallisce e scatta il fallback non-atomico `patch -p1`, o se `pm3-console.patch` viene aggiornata localmente, le build successive saltano la patch lasciando file parzialmente patchati o obsoleti.
- **Fix:** verificare un marker per ogni file toccato da ciascuna patch (e fallire su mismatch parziale) come misura immediata; poi migrare a staging pulito sotto `build/` (`P2-16`).
- **Effort:** M

### ✅ P1-03 — Overflow RX BLE non sveglia il reader bloccato *(RISOLTO — Step 3, 2026-12-20)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/pm3/BleByteStream.kt:60-87` (`offer`, `read`); `BleSpp.kt:537-553`
- **Problema:** `offer()` imposta `overflowed = true` e ritorna `false` senza chiamare `notEmpty.signalAll()`. `read()` controlla `overflowed` solo **prima** di entrare in `lock.withLock { while (sizeBytes == 0 && !closed) notEmpty.await() }`. Se il buffer va in overflow mentre il reader è in attesa o tra due letture, il pump resta bloccato o consuma uno stream corrotto.
- **Fix:** dentro `lock.withLock` in `offer()`, chiamare `notEmpty.signalAll()` anche sul ramo overflow; in `read()`, controllare `overflowed` dentro il lock sia nella condizione del `while (sizeBytes == 0 && !closed && !overflowed)` sia subito dopo il loop lanciando `IOException`.
- **Effort:** S

### ✅ P1-04 — Race sessione zombie dopo perdita link in `Pm3Client` *(RISOLTO — Step 3, 2026-12-20)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/pm3/Pm3Client.kt:116-130` (`onTransportGone`), `:211-233` (publish `CONNECTED`), `:290-303` (`abortNow`)
- **Problema:**
  1. In `connect()`, tra il check `if (abortRequested)` a riga 217 e `stateFlow.value = CONNECTED` a riga 232 non c'è ulteriore verifica: un `onTransportGone()` concorrente può chiudere il bridge e settare `DISCONNECTED`, subito sovrascritto da `CONNECTED`.
  2. `abortNow()` (riga 290) gira fuori `lifeCycleMutex`, condivide il flag `closing` con `disconnect()` (azzerandolo a riga 302 anche se `disconnect()` è ancora in corso) e chiama `nativeClose()` senza coordinamento.
  3. `onTransportGone()` si affida al collector `linkLost` del ViewModel per chiamare `abortNow()`: se `Pm3Client` è usato direttamente o se il link cade prima di `bridge.set(freshBridge)` (righe 184–212), il teardown nativo può mancare.
- **Fix:** separare `userClosing` (usato solo da `disconnect()` sotto `lifeCycleMutex`) da `abortRequested`; proteggere la pubblicazione `bridge`/`openedPort`/`CONNECTED` con un ultimo check atomico su `abortRequested` (e gestire il caso in cui `onTransportGone` arrivi mentre `freshBridge` non è ancora pubblicato); in `onTransportGone()` invocare subito `Pm3Native.nativeAbort()` e schedulare il teardown nativo in modo serializzato.
- **Effort:** M

### ✅ P1-05 — Stop e Disconnect inefficaci durante `CONNECTING` *(RISOLTO — Step 3, 2026-12-20)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/ui/console/Pm3ViewModel.kt:550-562` (`disconnect`), `:647-652` (`stopCurrent`); `pm3/Pm3Client.kt:365-369` (`requestStop`); `pm3/BleSpp.kt:51-54`; `pm3/BluetoothSpp.kt:189-234`
- **Problema:** durante `connect()`, `busyFlow.value == true`, quindi `disconnect()` ritorna subito e `stopCurrent()` chiama `client.requestStop()` che invoca solo `nativeAbort()` senza settare `abortRequested` né chiamare `classicBluetooth.cancelConnect()` / `bleBluetooth.cancelConnect()`. L'utente resta bloccato fino a ~33 s su BLE o indefinitamente su SPP (`socket.connect()` senza timeout).
- **Fix:** quando `connectionState.value == CONNECTING`, sia `stopCurrent()` sia `disconnect()` devono chiamare `client.cancelConnect()` (che imposta `abortRequested = true`, annulla `classicBluetooth`/`bleBluetooth`, chiude l'eventuale `freshBridge` e chiama `nativeAbort()`) e cancellare il job di connessione; aggiungere anche un timeout applicativo (`withTimeout`) per `BluetoothSpp.open()`.
- **Effort:** S

### ✅ P1-06 — `NdefFormatable`: `Ndef.get(tag)` è sempre `null` e la UI mostra comunque `DONE` *(RISOLTO — Step 1, 2026-12-15)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/nfc/NdefWriterViewModel.kt:195-201`, `:272-318` (`writeAndVerify`); `ui/nfc/NdefWriterScreen.kt:396-412`
- **Problema:** si entra nel ramo `NdefFormatable` (riga 294) **solo** quando `Ndef.get(tag)` a riga 272 ha restituito `null`. Su Android la `techList` di un oggetto `Tag` è **immutabile** dalla scoperta: quindi `val after = Ndef.get(tag)` a riga 302 è **sempre `null`** (codice morto) e `verified` è sempre `false`, ma `onTag` porta comunque lo stato a `DONE` con `CheckCircle` verde.
- **Nota critica sul fix:** lanciare semplicemente `VERIFY_FAILED` quando `verified == false` farebbe **fallire il 100% delle formattazioni di tag vergini**.
- **Fix:** dopo `formatable.format(message)`, verificare i byte scritti leggendo la memoria grezza tramite la tech presente sul `Tag` (`NfcA` pagine Type 2, `NfcV` blocchi Type 5, ecc.) cercando il TLV NDEF con `expectedBytes`; se nessuna tech di lettura grezza è disponibile, passare a uno stato `WAITING_VERIFY` che chiede all'utente un secondo tap (dove il nuovo `Tag` avrà `Ndef.get(newTag) != null`) invece di mostrare `DONE` non verificato.
- **Effort:** M

### ✅ P1-07 — Anti-downgrade aggirabile a parità di `versionCode` (o `<= 0`) *(RISOLTO — Step 1, 2026-12-15)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/update/ApkInstaller.kt:51` (`check`)
- **Problema:** `if (archiveCode in 1 until installedCode)` accetta sia `archiveCode == installedCode` sia `archiveCode <= 0`.
- **Fix:** `if (archiveCode <= installedCode) return Rejection.NOT_NEWER`.
- **Effort:** S

### ✅ P1-08 — Tasto Back di sistema aggira la guardia di scrittura NFC su 8 overlay *(RISOLTO — Step 1, 2026-12-15)*
- **Dove:**
  - **Mancante del tutto (6 schermate):** `ui/nfc/NfcRestoreScreen.kt:124`, `ui/nfc/TagInspectScreen.kt:169`, `ui/nfc/MagicUidScreen.kt:100`, `ui/nfc/MfuCounterScreen.kt:95`, `ui/nfc/MfcValueScreen.kt:115`, `ui/nfc/ApduConsoleScreen.kt:113`
  - **Implementato al contrario (2 schermate):** `ui/nfc/NdefWriterScreen.kt:94`, `ui/nfc/Type2PasswordScreen.kt:253`
- **Problema:** nelle 6 schermate senza `BackHandler` il tasto Back chiude l'Activity a metà scrittura/lettura NFC. Nelle 2 schermate con `BackHandler(enabled = !state.busy)` il comportamento è **ugualmente rotto**, perché quando `state.busy == true` il `BackHandler` si **disabilita** e lascia passare il Back all'Activity!
- **Fix:** su **tutte** le schermate overlay NFC usare sempre:
  ```kotlin
  BackHandler(enabled = true) {
      if (!state.busy) onClose() // oppure backToEdit() dove previsto
  }
  ```
- **Effort:** S

### ✅ P1-09 — Race su `streamBuffer` (`StringBuilder`) in `Pm3ViewModel` *(RISOLTO — Step 3, 2026-12-20)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/ui/console/Pm3ViewModel.kt:220`, `:310`, `:595`, `:655`, `:1404-1406`
- **Problema:** `appendChunk()` chiama `streamBuffer.append(text, flush)` **fuori** da `synchronized(linesLock)`. Durante uno script Lua interattivo il poller su `Dispatchers.IO` (riga 595), `waitingInput.collect` sul Main thread (riga 310) e `clearConsole()` (riga 655) accedono allo stesso `StringBuilder` contemporaneamente → rischio corruzione buffer / `IndexOutOfBoundsException`.
- **Fix:** spostare `streamBuffer.append(text, flush)` **dentro** `synchronized(linesLock)` insieme ad `appendLines` (unico blocco sincronizzato per mutazione buffer + lista righe).
- **Effort:** S

---

## P2 — Medi (correttezza protocolli, stabilità, hardening, performance, test, i18n)

### ✅ P2-01 — Race residue nel layer JNI *(RISOLTO — Step 2, 2026-12-20)*
- **Dove:** `core/pm3/src/main/cpp/pm3_jni.c:142-158`, `:198-206`; `patches/pm3-console.patch:13`, `:77`, `:181`, `:374`, `:379`, `:434`; `patches/pm3-cmdscript.patch:30`
- **Problema:**
  1. `OpenProxmark()`/`CloseProxmark()` in `native_open()` modificano `g_session.pm3_present` senza `g_grab_state_lock`, mentre `native_is_open()` e `native_grab()` lo leggono sotto `g_grab_state_lock` senza `g_api_lock`.
  2. `g_user_interrupt` è dichiarato `volatile bool` e letto con load plain in C, ma scritto con `__atomic_store_n(..., __ATOMIC_RELEASE)` (data race C11).
  3. `native_open()` non ha guardia di re-entry: se chiamato quando `g_session.pm3_present` è già `true`, sovrascrive `current_device` senza chiudere il precedente.
  4. `__atomic_store_n(&g_user_interrupt, false, ...)` in `native_exec()` può cancellare uno Stop premuto prima dell'ingresso in `native_exec()` (collegato a `P2-09`).
- **Fix:** `_Atomic bool g_user_interrupt` con load acquire ovunque; proteggere le transizioni di `g_session.pm3_present` in `native_open()` con `g_grab_state_lock`; rifiutare o chiudere prima in caso di re-entry su `native_open()`; azzerare `g_grabber_capture = false` in `free_grabber()`; usare un contatore di generazione o `nativeResetStop()` chiamato all'accettazione del comando.
- **Effort:** M

### ✅ P2-02 — `NewStringUTF` residuo e `NULL` senza eccezione su OOM in JNI *(RISOLTO — Step 2, 2026-12-20)*
- **Dove:** `core/pm3/src/main/cpp/pm3_jni.c:110-120`, `:139`, `:189`, `:194`, `:201`, `:223`; `Pm3Native.kt:21-39`
- **Problema:** a riga 194 (`cmd_copy == NULL`) `native_exec()` ritorna `NULL` senza eccezione Java pendente verso `String` non-nullabile in Kotlin (NPE garantita su OOM). Inoltre `sanitize_for_jni_utf8` sostituisce UTF-8 a 4 byte (emoji) con `?` invece di preservarlo.
- **Fix:** migrare `nativeOpen`, `nativeExec`, `nativeGrab` a `jbyteArray` + `String(bytes, Charsets.UTF_8)` in Kotlin (come da Invariante 5 in `AGENTS.md`) e lanciare esplicitamente `OutOfMemoryError` se `strdup` fallisce.
- **Effort:** M

### ✅ P2-03 — Verifica trailer MIFARE Classic incompleta (+ bug latente Key B) *(RISOLTO — Step 4, 2026-12-20)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/nfc/MfcRestorer.kt:413-433` (`writeTrailer`); `MfcFormatter.kt:171-177`
- **Problema:**
  1. Se `reauthenticate()` riesce (es. Key A era già `FF..FF`), `writeTrailer` e `MfcFormatter` marcano il trailer `VERIFIED` senza rileggere i byte `6..9` (access bit).
  2. Il fallback esistente a `MfcRestorer.kt:427` confronta `readBack[10..15]` con `payload[10..15]`, che **fallisce sempre** quando i nuovi access bit rendono Key B non leggibile (`000000000000`).
- **Fix:** dopo `writeWithRetry`, rileggere sempre il trailer e confrontare i byte `6..9` (access bit + GPB); verificare Key A e Key B tramite `authenticate()` (confrontando `readBack[10..15]` solo se `MfcAccess` prevede Key B leggibile). Applicare la stessa verifica access bit (`07 80 69`) in `MfcFormatter.kt:171`.
- **Effort:** S

### ✅ P2-04 — DESFire legacy (DES/2K3DES): quattro gap di sessione *(RISOLTO — Step 4, 2026-12-20)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/nfc/inspect/DesfireSession.kt:45-66`, `:109-111`, `:154-193`; `DesfireReader.kt:76-88`
- **Problema:**
  1. `authenticateDes()` (riga 186) non decifra `second.data` e **non verifica `RndA'`**.
  2. ***(Nuovo)*** A riga 190, per chiavi single-DES da 8 byte (`key + key`), la session key calcolata usa `rndA[4..7] || rndB[4..7]` (formula 2K3DES) invece di ripetere `rndA[0..3] || rndB[0..3]`.
  3. In `command()` (riga 62–65), in modalità `legacyDes && MACED` i 4 byte finali vengono troncati senza verificare il MAC.
  4. In `DesfireReader.readApplication()` (riga 76–86), dopo un errore su un file, la sessione viene riutilizzata sui file successivi con IV CMAC desincronizzata (o autenticazione invalidata su `0x91AE`).
- **Fix:** verificare `RndA'` in `authenticateDes` (sia `0x1A` sia `0x0A`); differenziare la derivazione session key 8-byte DES vs 16-byte 2K3DES; rifiutare i file `MACED` su sessione legacy (o calcolare/verificare il MAC DES/3DES); ri-autenticare o invalidare la sessione in `DesfireReader` dopo qualsiasi errore applicativo.
- **Effort:** M

### ✅ P2-05 — Chiave `000000000000` scartata da `MfcKeyMap` *(RISOLTO — Step 4, 2026-12-20)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/nfc/MfcKeyMap.kt:47-58`
- **Problema:** riga 53 (`if (key.all { it == 0.toByte() }) continue`) scarta la chiave all-zero da **tutte** le sorgenti, inclusi i file dizionario espliciti (`.dic`/`.keys`) dove `000000000000` è una delle chiavi reali più comuni su MIFARE Classic.
- **Fix:** filtrare `000000000000` solo per chiavi estratte da trailer dump mascherati (dove `00..00` indica chiave ignota), mai per chiavi provenienti da dizionari o input esplicito dell'utente.
- **Effort:** S

### ✅ P2-06 — `TagLostException` incoerente tra trasporti NFC *(RISOLTO — Step 4, 2026-12-20)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/nfc/AndroidTransports.kt:175-197` (`AndroidUltralightTransport`); `NfcRestoreViewModel.kt:454-485`
- **Problema:**
  1. `AndroidUltralightTransport.transceive()` non converte `TagLostException` in `TagUnusableException`: `MfuRestorer` la cattura nei `catch (_: IOException)` trattandola come password errata o lettura fallita.
  2. `AndroidClassicTransport` la converte in `TagUnusableException`, che però non matcha `catch (t: TagLostException)` a riga 454 di `NfcRestoreViewModel`, finendo in `RestoreStage.ERROR` generico e perdendo il report parziale delle scritture già eseguite.
- **Fix:** in `AndroidUltralightTransport` rilanciare `TagLostException` come `TagUnusableException` (o gestire esplicitamente `TagLostException` prima di `IOException` nei restorer) e trasportare l'eventuale report parziale fino alla UI in `NfcRestoreViewModel`.
- **Effort:** M

### ✅ P2-07 — Letture lunghe e scansione chiavi Classic non cancellabili *(RISOLTO — Step 4, 2026-12-20)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/nfc/TagInspectViewModel.kt:214`; `NfcRestoreViewModel.kt:417`; `MfcKeyMap.kt:66-97`
- **Problema:** `TagInspectViewModel` non salva il `Job` di ispezione/lettura e `close()` è ignorata se `busy`; `MfcKeyMap.build()` non accetta un predicato `abort: () -> Boolean`, quindi premere Annulla durante la scansione chiavi su Classic 4K non interrompe il doppio loop fino al termine.
- **Fix:** salvare e cancellare il `Job` in `TagInspectViewModel`; aggiungere `abort: () -> Boolean = { false }` a `MfcKeyMap.build()` controllandolo nel loop interno dei candidati.
- **Effort:** M

### ✅ P2-08 — Operazioni bloccanti di `Pm3Client` sul Main thread *(RISOLTO — Step 3, 2026-12-20)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/pm3/Pm3Client.kt:162-163`, `:184-191`, `:218-219`, `:258-259`, `:277-278`, `:384`; `Pm3ViewModel.kt:1302`
- **Problema:** `submitWork` usa `viewModelScope.launch` (Main dispatcher). `usb.open()` (IPC/kernel USB), `bridge.start()` (`Thread.sleep` retry + `CountDownLatch.await(3000)` = fino a ~4 s) e `bridge.stop()` (`thread.join(500)`) girano sul Main thread → rischio jank/ANR.
- **Fix:** spostare `openUsbPort()`, `freshBridge.start(...)`, `bridge.stop()` e `port.close()` sotto `withContext(Dispatchers.IO)` (e `NonCancellable + Dispatchers.IO` nei `finally`).
- **Effort:** S

### ✅ P2-09 — Stop da notifica perso all'avvio del comando *(RISOLTO — Step 2, 2026-12-20)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/pm3/Pm3OperationService.kt:32-36`; `pm3/Pm3Client.kt:326`; `cpp/pm3_jni.c:205`
- **Problema:** `Pm3OperationService.start()` azzera già `stopRequested` al momento dell'accettazione, ma poi `Pm3Client.exec()` (riga 326) e `native_exec()` (riga 205) lo azzerano una seconda volta, cancellando un eventuale Stop premuto nella finestra di avvio.
- **Fix:** rimuovere il reset tardivo in `Pm3Client.exec()` ed esporre un `nativeResetStop()` chiamato una sola volta all'accettazione del lavoro in `submitWork()` prima di aprire la finestra di Stop.
- **Effort:** S

### ✅ P2-10 — Sincronizzazioni deboli in `LocalSocketBridge`, `BleSpp` e `UsbCdc` *(RISOLTO — Step 3, 2026-12-20)*
- **Dove:** `pm3/LocalSocketBridge.kt:41-44`, `:161`, `:211`; `pm3/BleSpp.kt:250`, `:451`, `:561`; `pm3/UsbCdc.kt:124-140`, `:320`
- **Problema:**
  1. `LocalSocketBridge`: campi `server`/`client`/`deviceInput`/`deviceOutput`/`acceptThread` non `@Volatile`, `pumpSocketToUsb` non fa snapshot di `deviceOutput`, `stop()` non usa `AtomicBoolean`.
  2. `BleSpp`: `closeInternal()` usa check-then-act non atomico su `closed`; `onConnectionStateChange` scrive `this.gatt = gatt` **prima** di `if (closed) return`.
  3. `UsbCdc`: `requestPermission()` registra il receiver senza `try/catch` intorno a `manager.requestPermission()`, rischiando leak; `Output.write()` chiama `isAttached()` (Binder IPC) a ogni chunk e ha retry fino a `100 × 1 s = 100 s`.
- **Fix:** `AtomicBoolean` per le chiusure, snapshot/volatile nel bridge, controllo `if (closed) return` prima di `this.gatt = gatt` in `BleSpp`, `try/catch` su `requestPermission()`, check `isAttached()` solo su errore/timeout in `UsbCdc.Output.write()` con budget retry ragionevole.
- **Effort:** S

### ✅ P2-11 — Altre race di stato in `Pm3ViewModel` *(RISOLTO — Step 3, 2026-12-20)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/ui/console/Pm3ViewModel.kt:970` (`resetResources`), `:1050` / `:1110` (`updateJob`)
- **Problema:**
  1. `resetResources()` non passa dal gate `execMutex` (può sovrapporsi all'avvio di `connect()` prima che questo acquisisca `lifeCycleMutex`).
  2. `checkForUpdates()` e `downloadUpdate()` condividono lo stesso `updateJob`: la cancellazione del job precedente esegue `catch (CancellationException) { updateStateFlow.value = UpdateState.Idle }` che può sovrascrivere `UpdateState.Downloading` appena impostato dal nuovo job.
- **Fix:** far passare `resetResources()` da `submitWork()` (o `execMutex`); usare job separati o verificare `if (updateJob === coroutineContext[Job])` prima di mutare `updateStateFlow` sul ramo `CancellationException`.
- **Effort:** S

### ✅ P2-12 — `file_paths.xml` espone l'intera `filesDir` *(RISOLTO — Step 5, 2026-12-20)*
- **Dove:** `core/pm3/src/main/res/xml/file_paths.xml:4`
- **Problema:** `<files-path name="pm3home" path="" />` rende potenzialmente condivisibile tramite `FileProvider` l'intera HOME del client (inclusi `.console-history`, chiavi, configurazioni).
- **Fix:** rimuovere `<files-path path="" />` e condividere dump/report/log copiandoli nella cache `shared/` (già dichiarata a riga 6) con pulizia automatica.
- **Effort:** M

### ✅ P2-13 — Hardening Updater (redirect host, cap JSON, multi-signer) *(RISOLTO — Step 5, 2026-12-20)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/update/UpdateManager.kt:51`, `:153`; `update/ApkInstaller.kt:70-81`
- **Problema:**
  1. `UpdateManager.open()` usa `instanceFollowRedirects = true`: segue redirect verso qualunque host HTTPS (non solo GitHub/CDN).
  2. `UpdateManager.check()` (riga 51) usa `readText()` senza limite dimensione sul body JSON.
  3. `ApkInstaller.signerDigest()` confronta solo `signers.firstOrNull()` invece dell'intero insieme di certificati.
- **Fix:** disabilitare redirect automatici e gestirli manualmente (max 5 hop) con allowlist HTTPS su `api.github.com`, `github.com`, `*.githubusercontent.com` (necessario per i redirect dei release asset GitHub); applicare un cap di lettura (es. 1 MB) sul JSON di `check()`; confrontare il `Set<String>` completo dei digest dei signer in `ApkInstaller`.
- **Effort:** M

### ✅ P2-14 — Import file senza cap di dimensione in NFC e script *(RISOLTO — Step 5, 2026-12-20)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/nfc/NfcFileStore.kt:36-39`; `data/Pm3Script.kt:130-135`
- **Problema:** entrambi usano `source.copyTo(sink)` illimitato (`NfcFileStore` manca anche del `try/catch { target.delete() }` su errore). Un file scelto via SAF da centinaia di MB riempie lo storage interno.
- **Fix:** estrarre un helper condiviso `copyLimited(source, sink, maxBytes)` (es. 2 MB per chiavi/script, 64 MB per dump) con cleanup del file parziale su eccezione.
- **Effort:** S

### ✅ P2-15 — `NfcDumpSaver`: troncamento dopo 1000 collisioni e nessuna validazione nome su ISO 15693 *(RISOLTO — Step 5, 2026-12-20)*
- **Dove:** `core/pm3/src/main/java/com/farmacia/pm3android/nfc/NfcDumpSaver.kt:38-47`
- **Problema:** nel ramo `iso15693`, il loop `while (target.exists() && suffix < 1000)` esce al 1000° tentativo con `target` ancora esistente e `target.writeText(...)` lo sovrascrive/tronca. Inoltre `baseStem` non è sanificato contro path traversal (`../`) né verificato rispetto alla cartella canonica `dir`.
- **Fix:** usare `createNewFile()` atomico o fallire con `IOException` oltre il limite; validare nome e `target.canonicalFile.parentFile == dir.canonicalFile` all'ingresso di `save()`.
- **Effort:** S

### ✅ P2-16 — Build native: submodule sporcato in-place, fallback NDK e input/output Gradle *(RISOLTO — Step 7, 2026-12-20)*
- **Dove:** `scripts/prepare-pm3.sh:20`; `scripts/build-native.sh:65`; `core/pm3/build.gradle.kts:104-115`
- **Problema:** `prepare-pm3.sh` modifica file tracciati del submodule `third_party/proxmark3`; `build-native.sh` ripiega su qualsiasi NDK locale se manca il pin `27.2.12479018`; `buildPm3Native` include negli input la directory mutata dalla build stessa (e `src/main/lua-extra` non usata dal C++) e scrive l'output in `src/main/jniLibs/` fuori da `build/`.
- **Fix:** copiare/preparare i sorgenti PM3 in `core/pm3/build/pm3-src/`, fallire esplicitamente se manca l'NDK pinnato (a meno di flag esplicito), spostare l'output `.so` in `build/generated/jniLibs` registrato via `androidComponents` / `jniLibs.srcDirs`.
- **Effort:** L

### ✅ P2-17 — Compose: ricomposizioni alla radice e filtro console sincrono sul Main *(RISOLTO — Step 6, 2026-12-20)*
- **Dove:** `ui/Pm3App.kt:148-165`; `ui/console/ConsoleScreen.kt:185-191`; `ui/nfc/TagInspectScreen.kt:191-198`; `ui/nfc/HceEmulatorScreen.kt:292-294`
- **Problema:** 18 `collectAsState()` alla radice `Pm3App` ricompongono TopBar/BottomBar a ogni tick NFC; `ConsoleScreen` esegue `ConsoleAnsi.stripAnsi()` su fino a 5000 righe sul Main thread a ogni append quando la ricerca è aperta; `TagInspectScreen` (2204 righe) usa `Column` + `verticalScroll` invece di `LazyColumn`; `HceEmulatorScreen` ricompone l'intero form a ogni frame APDU/polling; `collectAsStateWithLifecycle()` non è mai usato (0 occorrenze in `ui/`).
- **Fix:** raccogliere alla radice solo i booleani `visible` (via `map { it.visible }.distinctUntilChanged()`) e delegare la raccolta dello stato completo ai singoli overlay; precalcolare il testo stripped o fare filtro su `Dispatchers.Default` con debounce in `ConsoleScreen`; isolare il log APDU/Polling HCE in un composable dedicato; adottare `collectAsStateWithLifecycle()`.
- **Effort:** M

### ✅ P2-18 — 11 overlay in un unico `Box` e perdita configurazione HCE su process death *(RISOLTO — Step 6, 2026-12-20)*
- **Dove:** `ui/Pm3App.kt:454-572`; `ui/nfc/HceEmulatorScreen.kt:107`
- **Problema:** 11 `if (...visible)` sovrapposti nello stesso `Box` con Z-order implicito dipendente dall'ordine nel codice (es. aprire `DumpEditor` da un altro overlay finisce sotto). Dopo process death `HceViewModel` perde regole custom e campi NDEF (nota: resettare `active = false` dopo process death è però **più sicuro** che riattivare l'emulazione in silenzio).
- **Fix:** introdurre una pila/host esplicito degli overlay in `Pm3App`; persistere regole custom e bozze NDEF in `SavedStateHandle` mantenendo `active = false` al ripristino.
- **Effort:** M

### ✅ P2-19 — Gap di test su componenti critici + vettore ECDSA invalido *(RISOLTO — Step 4/5/6, 2026-12-20)*
- **Dove:** `core/pm3/src/test/java/com/farmacia/pm3android/nfc/AdvancedNfcFeaturesTest.kt:36-54`, `:142-159`, `:188-215`; `update/UpdateManager.kt`, `update/ApkInstaller.kt`, `pm3/Pm3Client.kt`, `ui/console/Pm3ViewModel.kt`
- **Problema:**
  1. In `AdvancedNfcFeaturesTest.kt:36-54`, il test `originalityVerifierValidatesRealNtag21xSignatureAndCatchesCloneUid` **non asserisce mai `OriginalityStatus.VALID`** e la coppia `uid`/`sig` dichiarata alle righe 37–39 è stata verificata su `secp128r1` come **non valida** per alcuna chiave NXP.
  2. Il fake di `Type2PasswordTool` accetta qualsiasi password e restituisce sempre `pack`, senza simulare ACK vuoti né controllo `AUTH0`.
  3. Zero unit test JVM su `UpdateManager`, `ApkInstaller`, `Pm3Client` (connect/exec/abort/link-loss) e `Pm3ViewModel`.
- **Fix:** inserire un vettore NXP `secp128r1` realmente valido (o firmato in test con chiave nota su `verifyRaw`) con `assertEquals(VALID, ...)`; rendere il fake Type 2 stateful (verifica password, simula risposta vuota Android su `0xA2`, testa lockout evitato); introdurre seam testabili per `ApkInstaller`, `UpdateManager`, `Pm3Client` e gate di `Pm3ViewModel`.
- **Effort:** L

### ✅ P2-20 — Stringhe hardcoded fuori da `R.string` (esteso a tutti i file coinvolti) *(RISOLTO — Step 5, 2026-12-20)*
- **Dove:**
  - UI: `ui/nfc/Type2PasswordScreen.kt:329,348,356`
  - Trasporti PM3: `pm3/BleSpp.kt:155-508`, `pm3/BluetoothSpp.kt:168-238`
  - Motore NFC / HCE: `nfc/Type2PasswordTool.kt:93-206`, `nfc/AndroidTransports.kt:28-276`, `nfc/MfuRestorer.kt:255,277`, `nfc/Iso15693Dumper.kt:91,107`, `nfc/inspect/DesfireSession.kt:43-188`, `nfc/inspect/DesfireReader.kt:162,175`, `nfc/inspect/PlusSession.kt:41-185`, `nfc/hce/HceEngine.kt:101-278`
  - Updater: `update/UpdateManager.kt:76-167` (inglese hardcoded)
- **Problema:** errori e placeholder in italiano (o inglese nell'updater) bypassano la localizzazione EN/IT, violando l'invariante 7.
- **Fix:** sostituire i messaggi hardcoded nei motori puri con enum/eccezioni tipizzate mappate a `R.string.*` nei ViewModel/Client, mantenendo la parità 100% EN/IT.
- **Effort:** M

### ✅ P2-21 — Permessi GitHub Actions `contents: write` troppo ampi *(RISOLTO — Step 7, 2026-12-20)*
- **Dove:** `.github/workflows/android.yml:12-13`
- **Problema:** `permissions: contents: write` è dichiarato a livello di intero workflow invece che sul solo job di release su tag, concedendo permessi di scrittura anche sui run di PR/push ordinari.
- **Fix:** impostare `permissions: contents: read` a livello workflow e separare la pubblicazione release (su `refs/tags/`) in un job dedicato con `permissions: contents: write`.
- **Effort:** S

---

## P3 — Bassi (igiene tecnica, robustezza minore, CI)

### ✅ P3-01 — Runner Python senza `sink` non interrompibile *(RISOLTO — Step 2, 2026-12-20)*
- **Dove:** `core/pm3/src/main/python/pm3_runner.py:131-135`; `pm3/Pm3PythonRunner.kt:59`; `python/pm3.py:24-26`
- **Problema:** senza `onChunk`, `sink` è `None` e non viene installato alcun hook di interruzione (oggi `Pm3ViewModel` passa sempre `onChunk`, ma è una trappola per futuri chiamanti). Inoltre in `pm3.py:24-26`, se `_Bridge.console()` lancia eccezione, `self._grabbed_output` conserva l'output del comando precedente.
- **Fix:** passare sempre un `Pm3StreamSink` (con lambda no-op se `onChunk == null`) per tenere attivo `stopRequested()`; in `pm3.py` azzerare `self._grabbed_output = ""` prima della chiamata al bridge.
- **Effort:** S

### ✅ P3-02 — Dettagli JNI, `.cmd` e `prepare-pm3.sh` *(RISOLTO — Step 2 + 7, 2026-12-20)*
- **Dove:** `cpp/pm3_jni.c:124-132`; `patches/pm3-cmdscript.patch:25-33`; `scripts/prepare-pm3.sh:30`, `:213`
- **Problema:** `native_init` chiama `setenv()` senza lock e senza verificarne il ritorno; `pm3_cmdscript_run_pending` usa `char buf[256]` + `fgets`, spezzando righe `.cmd` > 255 byte in due comandi; `prepare-pm3.sh` non riestrae linenoise se cambia lo zip e `portable_dep_step` ritorna 0 silenziosamente se cambia il formato upstream.
- **Fix:** lock + check ritorno su `setenv`; usare `getline()` in `pm3_cmdscript_run_pending`; verificare la presenza del pattern atteso o già patchato in `portable_dep_step`.
- **Effort:** S

### ✅ P3-03 — CI, Configuration Cache e verifica ELF 16 KB *(RISOLTO — Step 7, 2026-12-20)*
- **Dove:** `.github/workflows/android.yml:25-115`; `core/pm3/build.gradle.kts:244-284`; `core/pm3/proguard-rules.pro:19`
- **Problema:** le GitHub Actions usano tag mobili (`@v7`, `@v6`, `@v4`) invece di SHA pinnati; manca uno step CI che controlli l'allineamento 16 KB (`LOAD` `p_align >= 16384`) di tutte le `.so` dentro l'APK release; `gradle.taskGraph.whenReady` + `doLast` in `build.gradle.kts` ostacolano la configuration cache.
- **Fix:** pinnare le action a SHA completi; aggiungere check `readelf -l` / `llvm-readelf` sulle `.so` estratte dall'APK release in CI; sostituire `whenReady` con un task di verifica configurazione-cache-safe. *(Nota: non restringere alla cieca `-keep class com.chaquo.python.**` senza test su dispositivo reale, poiché Chaquopy usa reflection/JNI interni).*
- **Effort:** M

### 🟡 P3-04 — Pulizia protocolli ISO 15693, Plus SL3 e HCE *(ISO 15693, Plus SL3 e HCE `Le` RISOLTI in Step 4; HCE lockscreen resta decisione prodotto)*
- **Dove:** `nfc/Iso15693Dumper.kt:33-60`; `nfc/inspect/PlusSession.kt:180-187`; `nfc/hce/HceEngine.kt:145`; `res/xml/apduservice.xml:10`
- **Problema:**
  1. `Iso15693Dumper.presentPasswordIfProvided()` chiama `Get Random Number (0xB2)` una sola volta prima del loop `0x01`/`0x02` (su NXP ICODE SLIX2 il secondo `PRESENT_PASSWORD` riusa un random scaduto) e ignora la risposta del tag.
  2. `PlusSession.payload()` (riga 183) tronca silenziosamente frame più lunghi di `expected` (e `expected + 2`).
  3. `HceEngine.handleReadBinary()` (riga 145) legge `apdu[apdu.lastIndex]` invece di distinguere Case 2S (`size == 5`), Case 2E (`size == 7 && apdu[4] == 0`) e rifiutare APDU malformate con `6700`.
  4. `apduservice.xml:10` imposta `android:requireDeviceUnlock="false"` (se l'utente lascia HCE attivo e blocca il telefono, il tag emulato resta esposto).
- **Fix:** richiedere un `0xB2` fresco per ciascun `pwdId` e verificare il flag errore risposta; accettare in `PlusSession` solo `expected` o `expected + 2` (CRC); parsare correttamente short/extended `Le` in `HceEngine`; valutare opt-in/auto-disattivazione HCE a schermo bloccato.
- **Effort:** M

### 🟡 P3-05 — Micro-fix sparsi *(Kotlin RISOLTI in Step 3; CMake visibility in Step 7)*
- **Dove:** `pm3/BluetoothSpp.kt:233`; `ui/console/Pm3ViewModel.kt:675`, `:1344-1358`; `cpp/CMakeLists.txt:85-88`
- **Problema:** `Thread.sleep(RETRY_BACKOFF_MS)` dentro `suspend fun open` in `BluetoothSpp`; `persistHistory` lancia coroutine concorrenti con snapshot catturato fuori `historyLock` (possibile scrittura out-of-order); `fileOpBusyFlow` booleano senza conteggio operazioni in volo; `C_VISIBILITY_PRESET default` esporta tutti i simboli di `libpm3android.so`.
- **Fix:** usare `delay(RETRY_BACKOFF_MS)`; leggere `historyFlow.value` dentro `historyLock` o serializzare su un `Channel(CONFLATED)`/Mutex; usare un contatore atomico per `fileOpBusyFlow`; valutare `C_VISIBILITY_PRESET hidden` lasciando visibile `JNI_OnLoad` (`JNIEXPORT`).
- **Effort:** S

---

# 4. Piano Operativo Passo-Passo (Sicuro e Incrementale)

Ogni step è progettato per essere **autonomo, atomico e reversibile**, con gate di verifica obbligatori prima di passare al successivo:

```bash
# Gate standard alla fine di OGNI step:
./gradlew :core:pm3:testDebugUnitTest -PskipNative=true -PskipSync=true
./gradlew :core:pm3:lintDebug -PskipNative=true -PskipSync=true
./gradlew :core:pm3:assembleRelease -PskipNative=true -PskipSync=true -PallowIncompleteRelease=true
```

*(Per gli step che toccano codice C/JNI o patch in `patches/`, aggiungere una build nativa completa `./gradlew :core:pm3:assembleDebug`)*

---

## ✅ Step 1 — Scritture NFC sicure & Guardie Back/Updater (`P0-01`, `P0-02`, `P0-03`, `P1-06`, `P1-07`, `P1-08`) — COMPLETATO (2026-12-15)
**Obiettivo:** eliminare subito tutti i rischi di lockout/corruzione tag, falsi `DONE` e downgrade APK, senza toccare ancora il layer C/NDK né i trasporti PM3.

- [x] **`Type2PasswordTool.kt` (P0-01):** tolleranza risposta vuota mantenuta, `tryAuthPack(targetPwd)` con verifica 2-byte `PACK` eseguita prima di `CFG0`/`CFG1`, rollback `CFG0`/`CFG1` su mismatch post-scrittura.
- [x] **`MfuRestorer.kt` (P0-02):** `authenticate(dumpPwd)` + confronto `dumpPack` prima di `CFG0`/`CFG1`; `PACK`/`PWD` promossi a `VERIFIED` o marcati `FAILED(VERIFY_FAILED)` con `configBlocked = true`.
- [x] **`MagicUidAndroid.kt` + `MagicUidScreen.kt` (P0-03):** rollback Ultralight inclusivo (`attempted = index + 1`) con read-back di conferma `0..2`, rimosso `readBack` sintetico su Classic, icona `Warning` su UI quando `!verified`.
- [x] **`NdefWriterViewModel.kt` + `NdefWriterScreen.kt` + `strings.xml` EN/IT (P1-06):** rimossa chiamata morta `Ndef.get(tag)` dopo format, aggiunta verifica grezza `NfcA`/`NfcV` + `NdefFormatVerifier.containsNdefTlv()` e stato esplicito `WAITING_VERIFY` per secondo tap con `Ndef.get(newTag)`.
- [x] **`ApkInstaller.kt` (P1-07):** rifiuta `archiveCode <= installedCode` tramite helper puro testabile `isNewerVersionCode()`.
- [x] **Tutti gli 8 overlay NFC (P1-08):** `BackHandler(enabled = true) { if (!state.busy) ... }` corretto in `NdefWriterScreen`, `Type2PasswordScreen` e aggiunto in `NfcRestoreScreen`, `TagInspectScreen`, `MagicUidScreen`, `MfuCounterScreen`, `MfcValueScreen`, `ApduConsoleScreen`.
- [x] **Test JVM aggiunti:** `AdvancedNfcFeaturesTest` (+4 test: fake stateful Type 2 + ACK vuoto Android + lockout evitato su PWD droppata, `MagicUidAndroid.rollbackPages`, `NdefFormatVerifier` short/extended TLV, `ApkInstaller.isNewerVersionCode`) e `MfuRestorerTest` (+1 test ACK spurio su PWD).
- [x] **Gate verificati (2026-12-15):** `:core:pm3:testDebugUnitTest` ✅ · `:core:pm3:lintDebug` ✅ · `:core:pm3:assembleRelease -PskipNative=true -PskipSync=true -PallowIncompleteRelease=true` (R8) ✅.

---

## ✅ Step 2 — Deadlock JNI, Race C/C++ e Python Runner (`P1-01`, `P2-01`, `P2-02`, `P2-09`, `P3-01`, `P3-02` JNI/`.cmd`) — COMPLETATO (2026-12-20)
**Obiettivo:** rendere il bridge JNI immune da deadlock, data race C11 e crash OOM/UTF-8.

- [x] **`patches/pm3-console.patch` + `patches/pm3-cmdscript.patch`:**
  - `static _Atomic bool g_user_interrupt` incapsulato in `ui.c` (`#include <stdatomic.h>`) con accessor C/C++ safe `pm3_user_interrupt_get()` (`memory_order_acquire`) e `pm3_user_interrupt_set()` (`memory_order_release`).
  - Azzerato `g_grabber_capture = false` in `free_grabber()`.
  - Sostituito `char buf[256]` + `fgets` con `getline()` + `free(buf)` in `pm3_cmdscript_run_pending`.
- [x] **`core/pm3/src/main/cpp/pm3_jni.c` + `Pm3Native.kt` + `Pm3Client.kt` + `Pm3ViewModel.kt`:**
  - `native_close()`: chiama `pm3_user_interrupt_set(true)` e `pm3_input_cancel()` **prima** di `pthread_mutex_lock(&g_api_lock)`.
  - Aggiunto stato JNI dedicato `g_jni_open` protetto da `g_grab_state_lock`, re-entry guard in `native_open()`, lock + check ritorno `setenv` in `native_init()`.
  - Aggiunto `nativeResetStop()` chiamato una sola volta in `Pm3ViewModel.submitWork()` (rimosso reset tardivo in `Pm3Client.exec()` e `native_exec()`).
  - Migrati `nativeOpenBytes`, `nativeExecBytes`, `nativeGrabBytes` a `jbyteArray` + decodifica `String(bytes, Charsets.UTF_8)` in Kotlin (con `throw_oom` su `strdup == NULL`).
- [x] **`core/pm3/src/main/python/pm3.py` + `Pm3PythonRunner.kt` (`P3-01`):**
  - `pm3.py`: azzerato `self._grabbed_output = ""` prima della chiamata a `_Bridge.console(...)`.
  - `Pm3PythonRunner.kt`: passa sempre un `Pm3StreamSink` (buffering in `StringBuilder` se `onChunk == null`) mantenendo lo stop hook sempre attivo; `resetStop()` delega a `Pm3Native.resetStop()`.
- [x] **Gate verificati (2026-12-20):** `:core:pm3:buildPm3Native` (`libpm3android.so` 23 MB compilata con Clang 21) ✅ · `:core:pm3:testDebugUnitTest` ✅ · `:core:pm3:lintDebug` ✅ · `:core:pm3:assembleRelease -PskipSync=true -PallowIncompleteRelease=true` (R8) ✅. *(Resta verifica manuale su PM3 reale: script Lua con `io.read()` + Stop/detach).*

---

## ✅ Step 3 — Hardening Trasporti PM3 & Gate Concorrenza ViewModel (`P1-03`, `P1-04`, `P1-05`, `P1-09`, `P2-08`, `P2-10`, `P2-11`, `P3-05` Kotlin) — COMPLETATO (2026-12-20)
**Obiettivo:** zero ANR su Main thread, stop immediato in `CONNECTING`, nessuna sessione zombie, nessun crash su `streamBuffer`.

- [x] **`BleByteStream.kt` + `BleByteBufferTest.kt` (`P1-03`):** `notEmpty.signalAll()` su overflow in `offer()`, controllo `overflowed` dentro `lock.withLock` prima e dopo `notEmpty.await()` in `read()`; aggiunti 2 nuovi test di concorrenza in `BleByteBufferTest.kt` (359 test totali).
- [x] **`LocalSocketBridge.kt`, `BleSpp.kt`, `UsbCdc.kt`, `BluetoothSpp.kt` (`P2-10`, `P3-05`, `P1-05`):**
  - `LocalSocketBridge`: `@Volatile` sui campi condivisi, snapshot `output` in `pumpSocketToUsb`, `stopped = AtomicBoolean` in `stop()`.
  - `BleSpp`: `closedFlag = AtomicBoolean` in `closeInternal()`, check `if (closed) return` prima di `this.gatt = gatt` in `onConnectionStateChange`.
  - `UsbCdc`: `try/catch` con `unregisterReceiver` intorno a `requestPermission()`, `isAttached()` spostato sul solo ramo errore/timeout in `Output.write()` con `WRITE_MAX_RETRIES = 15`.
  - `BluetoothSpp`: `delay(RETRY_BACKOFF_MS)` al posto di `Thread.sleep` e `withTimeout(10_000L)` per ogni tentativo `socket.connect()`.
- [x] **`Pm3Client.kt` (`P1-04`, `P1-05`, `P2-08`):**
  - `usb.open()`, `bridge.start()`, `bridge.stop()` e `port.close()` eseguiti sempre su `Dispatchers.IO` (`NonCancellable + Dispatchers.IO` nei `finally`).
  - Separato `userClosing` da `abortRequested`, introdotto `stateLock` atomico sulla pubblicazione `CONNECTED` e tracciamento `connectingBridge`/`connectingPort`, aggiunto `cancelConnect()`.
- [x] **`Pm3ViewModel.kt` (`P1-05`, `P1-09`, `P2-11`, `P3-05`):**
  - `appendChunk()` serializzato interamente dentro `synchronized(linesLock)` (`appendLinesLocked`).
  - `disconnect()` e `stopCurrent()` abortiscono `CONNECTING` chiamando `client.cancelConnect()` + `execJob?.cancel()`.
  - `resetResources()` serializzato via `submitWork()`; `updateCheckJob`/`updateDownloadJob` separati con guard su `CancellationException`; `activeFileOps = AtomicInteger` per `fileOpBusyFlow`; `persistHistory()` legge `historyFlow.value` dentro `historyLock`.
- [x] **Gate verificati (2026-12-20):** `:core:pm3:testDebugUnitTest` ✅ · `:core:pm3:lintDebug` ✅ · `:core:pm3:assembleRelease -PskipNative=true -PskipSync=true -PallowIncompleteRelease=true` (R8) ✅. *(Resta verifica manuale su hardware reale: detach USB/BT/BLE a metà comando e Stop durante `CONNECTING`).*

---

## ✅ Step 4 — Correttezza Protocolli NFC & Test Crittografici (`P2-03`, `P2-04`, `P2-05`, `P2-06`, `P2-07`, `P2-19` NFC, `P3-04`) — COMPLETATO (2026-12-20)
**Obiettivo:** chiudere tutti i gap di protocollo NFC puro e rafforzare i test di regressione.

- [x] **`MfcAccess.kt` + `MfcRestorer.kt` + `MfcFormatter.kt` (`P2-03`):** aggiunto `MfcAccess.isKeyBReadable()`; verifica obbligatoria dei byte `6..9` (access bit) su ogni trailer scritto + verifica Key B via `readBlock` (se leggibile) o `authenticate(..., keyA = false)` (se mascherata).
- [x] **`MfcKeyMap.kt` (`P2-05`, `P2-07`):** `flatten(..., allowZeroKey = true)` preserva la chiave reale `000000000000`; `build(..., abort)` interrompe subito il doppio loop su cancellazione (propagato in `MfcRestorer` e `MfcFormatter`).
- [x] **`DesfireSession.kt` + `DesfireReader.kt` (`P2-04`):** verifica mutua `RndA'` in `authenticateDes()`, derivazione session key 8-byte Single DES ripetuta (`rndA[0..3] || rndB[0..3]`), rifiuto esplicito di file `MACED` in legacy DES senza verifica MAC, ri-autenticazione automatica in `DesfireReader` dopo errore applicativo per riallineare l'IV CMAC.
- [x] **`RestoreModel.kt` + `AndroidTransports.kt` + `NfcRestoreViewModel.kt` + `TagInspectViewModel.kt` (`P2-06`, `P2-07`):** `AndroidUltralightTransport` mappa `TagLostException` → `TagUnusableException`; `TagUnusableException` porta `partialReport` preservato in `NfcRestoreViewModel`; `TagInspectViewModel` traccia e cancella `activeJob` su `close()`/`retry()`.
- [x] **`Iso15693Dumper.kt` + `PlusSession.kt` + `HceEngine.kt` (`P3-04`):** `0xB2` Get Random Number fresco per ogni `pwdId` con verifica risposta e `TagAuthException` su rifiuto; `PlusSession.payload()` accetta solo `expected` o `expected + 2`; `HceEngine.handleReadBinary()` gestisce Case 2S (5B) e Case 2E (7B extended `Le`) e rifiuta lunghezze malformate con `6700`. *(Confermato intatto `FelicaProbe.kt`).*
- [x] **Test JVM (`AdvancedNfcFeaturesTest.kt` + `DesfireReaderTest.kt`, `P2-19`):** sostituito vettore ECDSA invalido con campioni reali NXP NTAG21x (`secp128r1`) e DESFire EV2 (`secp224r1`) da Proxmark3 `recover_pk.py` asserendo `OriginalityStatus.VALID`; aggiunti test per `MfcKeyMap` (chiave zero + `abort`), `Iso15693Dumper` (random fresco + rifiuto password), `HceEngine` (Case 2E + `6700`), DESFire Single DES (`RndA'` + session key) e IV recovery multi-file (**363 test totali**).
- [x] **Gate verificati (2026-12-20):** `:core:pm3:testDebugUnitTest` (363/363) ✅ · `:core:pm3:lintDebug` ✅ · `:core:pm3:assembleRelease -PskipNative=true -PskipSync=true -PallowIncompleteRelease=true` (R8) ✅.

---

## ✅ Step 5 — Storage, `FileProvider`, Updater Hardening & Localizzazione (`P2-12`, `P2-13`, `P2-14`, `P2-15`, `P2-19` updater/storage, `P2-20`) — COMPLETATO (2026-12-20)
**Obiettivo:** chiudere l'esposizione di `filesDir`, blindare import/export e updater, azzerare le stringhe hardcoded.

- [x] **Storage bounded & salvataggio sicuro (`StreamCopy.kt`, `NfcFileStore.kt`, `Pm3Script.kt`, `Pm3ViewModel.kt`, `NfcDumpSaver.kt` — `P2-14`, `P2-15`):**
  - Introdotto `StreamCopy.copyLimited()` condiviso (`MAX_KEY_OR_SCRIPT_BYTES = 2 MB` su `NfcFileStore.import()` e `Pm3ScriptStore.import()`, `MAX_IMPORT_BYTES = 64 MB` su `Pm3ViewModel.importFile()`) con eliminazione del file parziale su eccezione.
  - `NfcDumpSaver.save()` delega a `saveToDirectory()` con validazione nome (`MfuDumpFiles.fileName`), verifica appartenenza canonica (`canonicalFile.parentFile == canonicalDir`) e `createExclusiveTarget()` atomico via `createNewFile()` che fallisce con `IOException` oltre 1000 collisioni invece di troncare.
- [x] **`FileProvider` ristretto (`res/xml/file_paths.xml`, `ui/components/Common.kt`, `ui/files/FilesScreen.kt` — `P2-12`):**
  - Rimosso `<files-path name="pm3home" path="" />` da `file_paths.xml`.
  - Aggiunto `stageFileForShare()` in `Common.kt` (staging in `cacheDir/shared/` con pulizia automatica dei file temporanei > 1 ora e check canonico); `FilesScreen.shareFile()` esegue lo staging su `Dispatchers.IO` prima di invocare `FileProvider.getUriForFile()`.
- [x] **Updater & `ApkInstaller` hardening (`UpdateManager.kt`, `ApkInstaller.kt` — `P2-13`, `P2-19`):**
  - `UpdateManager`: disabilitati redirect automatici (`instanceFollowRedirects = false`); `openFollowingRedirects()` segue manualmente fino a 5 hop validando HTTPS + allowlist (`api.github.com`, `github.com`, `*.githubusercontent.com`); `readTextLimited()` limita a 1 MB il JSON di `check()` e a 4 KB gli error body.
  - `ApkInstaller`: `signerDigests()` + `signersMatch()` confrontano l'intero `Set<String>` dei digest SHA-256 dei certificati di firma.
  - Nuovi test JVM: `UpdateHardeningTest.kt` (7 test: allowlist URL, resolveRedirect, redirect chain, max hop limit, untrusted target, JSON cap, multi-signer set) e `StorageHardeningTest.kt` (2 test: `StreamCopy` boundary/overflow, `NfcDumpSaver` path traversal e collision exhaustion senza troncamento) — **41 file / 372 test totali**.
- [x] **Localizzazione integrale EN/IT (`NfcErrorCode.kt`, `RestoreModel.kt`, `DesfireClient.kt`, `DesfireSession.kt`, `DesfireReader.kt`, `PlusSession.kt`, `Type2PasswordTool.kt`, `AndroidTransports.kt`, `MfuRestorer.kt`, `Iso15693Dumper.kt`, `HceEngine.kt`, `BluetoothSpp.kt`, `BleSpp.kt`, `Type2PasswordScreen.kt`, `UpdateManager.kt`, `NfcRestoreViewModel.kt`, `MfuCounterViewModel.kt`, `MfcValueViewModel.kt`, `MagicUidViewModel.kt`, `values/strings.xml`, `values-it/strings.xml` — `P2-20`):**
  - Introdotti `NfcErrorCode`, `CodedNfcError`, `NfcIoException` e `NfcErrorFormatter` per localizzare tutti gli errori dei motori NFC puri ai confini Android senza introdurre `Context` nella logica pura.
  - Localizzate tutte le stringhe di `UpdateManager`, `BluetoothSpp`, `BleSpp` e `Type2PasswordScreen`; uniformati i log tecnici APDU di `HceEngine`; parità verificata **1114 EN / 1114 IT (0 differenze)**.
- [x] **Gate verificati (2026-12-20):** `:core:pm3:testDebugUnitTest` (372/372) ✅ · `:core:pm3:lintDebug` ✅ · `:core:pm3:assembleRelease -PskipNative=true -PskipSync=true -PallowIncompleteRelease=true` (R8) ✅ · Parità `strings.xml` (1114/1114) ✅.

---

## ✅ Step 6 — Decomposizione `Pm3ViewModel` & Ottimizzazione Compose UI (`P2-17`, `P2-18`, `P2-19` gate/console) — COMPLETATO (2026-12-20)
**Obiettivo:** ridurre la complessità di `Pm3ViewModel` (~1450 righe), azzerare ricomposizioni inutili e regolarizzare gli overlay.

- [x] **Decomposizione `Pm3ViewModel` (senza cambiare l'API verso le schermate, da ~1456 a ~820 righe):**
  - Estratti `ExecutionGate.kt` (mutex, `busy`, `abortGraceJob`, `cancelActive`), `ConsoleController.kt` (ring buffer 5000 righe, `ConsoleLine.plain` lazy-cached, `streamBuffer`, storico persistito atomico, `lastResult`), `FilesController.kt` (files, scripts, import/export, backup/restore impostazioni) e `UpdateController.kt` (check, download, install).
  - Aggiunto `ConsoleAndGateTest.kt` (3 test JVM su serializzazione mutex, grace-abort con mutex ancora detenuto, streaming + ring buffer + dedup cronologia) — **42 file / 375 test totali**.
- [x] **Ottimizzazione UI Compose (`P2-17`, `P2-18`):**
  - `Pm3App.kt`: rimosse le 12 raccolte complete alla radice (`files` + 11 overlay); introdotto `Pm3OverlayHost` con selettori booleani `distinctUntilChanged()`, stack esplicito `OverlayId` (Z-order deterministico sull'ultimo overlay aperto) e raccolta dello stato completo isolata dentro ciascun overlay attivo.
  - `ConsoleScreen.kt`: filtro ricerca spostato su `Dispatchers.Default` via `produceState` con debounce 60 ms usando `ConsoleLine.plain` pre-cached (zero `stripAnsi` sul Main thread).
  - `HceEmulatorScreen.kt`: estratti `HceSessionStatusPill`, `HcePollingLogCard` e `HceApduLogCard` (i frame APDU/polling live non ricompongono il form); aggiunta persistenza di bozze NDEF e regole APDU in `SavedStateHandle` con ripristino sicuro `active = false` / `observeModeEnabled = false` dopo process death.
  - `TagInspectScreen.kt`: migrato il layout principale da `Column` + `verticalScroll` a `LazyColumn` (`resultItems`) con chiavi stabili per sezione.
  - Migrato il 100% di `ui/` (`Pm3App`, `ConsoleScreen`, `DeviceScreen`, `Pm3ToolsScreen`, `FilesScreen`, `NfcScreen`, `ScriptsSection`, `SettingsScreen`, `HceEmulatorScreen`) da `collectAsState()` a `collectAsStateWithLifecycle()` (0 occorrenze residue).
- [x] **Gate verificati (2026-12-20):** `:core:pm3:testDebugUnitTest` (375/375) ✅ · `:core:pm3:lintDebug` ✅ · `:core:pm3:assembleRelease -PskipNative=true -PskipSync=true -PallowIncompleteRelease=true` (R8) ✅.

---

## ✅ Step 7 — Build Native Isolata, Hardening CI & Pulizia Finale (`P1-02`, `P2-16`, `P2-21`, `P3-02`, `P3-03`, `P3-05` CMake) — COMPLETATO (2026-12-20)
**Obiettivo:** build riproducibile senza sporcare il submodule git e pipeline CI blindata.

- [x] **`scripts/prepare-pm3.sh` + `scripts/build-native.sh` + `patches/*.patch` + `core/pm3/build.gradle.kts` (`P1-02`, `P2-16`, `P3-02`, `P3-03`):**
  - `prepare-pm3.sh` prepara i sorgenti PM3 (`client/`, `common/`, `common_fpga/`, `include/`, `tools/mkversion.sh`) in `core/pm3/build/pm3-src/` con impronta `.prepare-stamp` (HEAD submodule + SHA-256 patch, zip linenoise e script), verifica marker per **tutti** i file toccati dalle 3 patch e fallimento esplicito in `portable_dep_step`; `third_party/proxmark3` resta 100% pulito (`git status` vuoto).
  - Scoperto e corretto durante lo staging pulito un conteggio hunk off-by-one (`+61,18` → `+61,19`) in `patches/pm3-console.patch:176` che avrebbe fallito su checkout vergine CI.
  - `build-native.sh` impone l'NDK pinnato `27.2.12479018` salvo override esplicito `ALLOW_FALLBACK_NDK=1`, rimuove eventuali copie legacy in `src/main/jniLibs/` e deposita `libpm3android.so` in `core/pm3/build/generated/jniLibs/arm64-v8a/`.
  - `core/pm3/build.gradle.kts`: rimosso `src/main/lua-extra` dagli input C++, registrato `generated/jniLibs` in `sourceSets["main"].jniLibs.directories`, rimosso `gradle.taskGraph.whenReady` in favore di `doFirst`/`doLast` Configuration-Cache safe su `assembleRelease`.
- [x] **`.github/workflows/android.yml` (`P2-21`, `P3-03`):**
  - `permissions: contents: read` a livello workflow; pubblicazione release isolata in un job dedicato `release` con `permissions: contents: write`.
  - Tutte le 7 GitHub Actions pinnate a commit SHA immutabili risolti via `git ls-remote`.
  - Aggiunti step automatici di verifica parità chiavi `strings.xml` EN/IT, allineamento ELF 16 KB (`LOAD Align >= 16384`) su tutte le `.so` nell'APK e presenza del simbolo esportato `JNI_OnLoad` in `libpm3android.so`.
- [x] **`core/pm3/src/main/cpp/CMakeLists.txt` (`P3-05`):** abilitati `C_VISIBILITY_PRESET hidden` e `CXX_VISIBILITY_PRESET hidden` (verificato localmente con `llvm-nm -D`: `JNI_OnLoad` esportato; `llvm-readelf -lW`: tutti e 3 i segmenti `LOAD` allineati a `0x4000` / 16 KB; dimensione ridotta a 22 MB).
- [x] **Documentazione aggiornata:** `CHANGELOG.md`, `AGENTS.md`, `docs/audit-2026-11.md` e `analisi.md` (v9).
- [x] **Gate finali verificati (2026-12-20):** `:core:pm3:buildPm3Native` ✅ · `:core:pm3:testDebugUnitTest` (375/375) ✅ · `:core:pm3:lintDebug` ✅ · `:core:pm3:assembleDebug` ✅ · `:core:pm3:assembleRelease -PallowIncompleteRelease=true` (R8) ✅.

---

# 5. Decisioni di Prodotto Aperte (da confermare prima di Step 5–7)

1. **HCE a telefono bloccato (`apduservice.xml:10`, `P3-04`):** oggi `requireDeviceUnlock="false"` permette all'emulazione attiva di rispondere a schermo spento (comodo per badge/POS, ma espone NDEF se dimenticata attiva). Vuoi mantenerlo così, richiedere sblocco (`true`), o disattivare automaticamente `HceRegistry` allo spegnimento dello schermo?
2. **Flavor leggero senza Chaquopy?** Non è più urgente per il tema 16 KB (Chaquopy `17.1.0` + Python `3.14` è già compatibile), ma resta una scelta utile se vuoi una variante APK più leggera senza script `.py`.
3. **`minSdk 26` resta?** Alzarlo (es. 29/31) semplificherebbe permessi BLE/USB ma taglierebbe Android 8–9/10. Nessun bug dipende da questa scelta.
4. **Hardware disponibile per validazione finale:** hai a disposizione per i test manuali post-fix un **tag NTAG21x sacrificabile**, una **card Classic 4K / Gen2 / Gen3**, una **DESFire legacy (DES/3DES)** e un **Proxmark3 su USB + BlueShark SPP + BWM BLE**?
5. **Chiavi nei trailer Classic (`README.md`):** confermi che includere le chiavi provate nei trailer dei dump salvati (e il file `-key.bin` affiancato) resta il comportamento desiderato di default?

---

# 6. Standard & Competenze da Senior Android / Systems Engineer

Linee guida operative da applicare in ogni modifica per portare **RFIDtools** a standard di qualità flagship (pulita, veloce, sicura, manutenibile e affidabile al 100% sul campo).

### 1. Architettura & Clean Design (Kotlin / Android)
- **Separazione netta Domain vs Android:** tutta la logica di protocollo, crittografia, parsing, diff, layout e validazione vive in classi Kotlin pure (zero import `android.*`), testabili in millisecondi su JVM con `unitTests.isReturnDefaultValues = false`. Gli adapter Android (`AndroidTransports`, `UsbCdc`, `BleSpp`, `BluetoothSpp`, `NfcSession`) devono rimanere sottili e facilmente sostituibili da fake/seam.
- **Unidirectional Data Flow (UDF) & Stato Immutabile:** una singola fonte di verità (`StateFlow<UiState>` immutabile), eventi one-shot su `Channel(BUFFERED)`, niente stati duplicati o flag booleani incoerenti.
- **Responsabilità singola:** decomporre i "God ViewModel" in controller/repository coesi (`ExecutionGate`, `DeviceConnectionController`, `ConsoleController`, `FilesRepository`, `UpdateController`) con dipendenze esplicite.

### 2. Concorrenza, Coroutines & Zero ANR
- **Main Thread sacro:** mai eseguire I/O disco, IPC `UsbManager`, `Thread.sleep`, `CountDownLatch.await`, `thread.join`, parsing regex su 5000 righe o chiamate JNI bloccanti sul Main thread. Usare sempre `Dispatchers.IO` (I/O bloccante) o `Dispatchers.Default` (CPU/filtri/crypto).
- **Structured Concurrency & Cancellazione Cooperativa:** salvare e cancellare i `Job` delle operazioni lunghe; in tutti i blocchi `finally` che rilasciano risorse native/hardware usare sempre `withContext(NonCancellable + Dispatchers.IO)`; mai ingoiare `CancellationException`.
- **Sincronizzazione esplicita:** preferire `Mutex`, `AtomicBoolean`/`AtomicReference` e lock unici coerenti al posto di check-then-act su `@Volatile`. Mai condividere `StringBuilder` o collezioni mutabili tra thread senza lock.

### 3. Ingegneria di Sistema: JNI, C/C++ & Hardware RF/NFC
- **Disciplina C11/JNI:**
  - Ordine di acquisizione lock fisso e documentato (mai invertire `g_api_lock` e `g_grab_state_lock`; mai acquisire un lock bloccante senza prima risvegliare eventuali condvar in attesa).
  - Usare `_Atomic` con semantica acquire/release (mai mescolare `volatile` plain load con `__atomic_store_n`).
  - Passare sempre `jbyteArray` invece di `NewStringUTF` su output arbitrari e gestire ogni `NULL`/OOM con eccezioni JNI esplicite.
  - Mai chiamare `exit()` o `abort()` dentro una `.so` caricata da un'app Android.
- **Hardware Write-Safety (RFID/NFC):**
  - Ogni scrittura su tag fisico deve seguire il ciclo **Pre-check → Scrittura ordinata → Verifica reale (read-back / `PWD_AUTH` + `PACK`) → Rollback verificato su errore**.
  - Conoscere le reali peculiarità dello stack NFC Android (es. `0xA2` con ACK `0x0A` assorbito → `ByteArray(0)`; `Tag.techList` immutabile dopo `NdefFormatable.format()`; invalidazione sessione Crypto1 al cambio UID; Key B mascherata a `00..00` in base agli access bit).
  - Non fidarsi mai di campi controllati dal tag senza limiti superiori (lunghezze record, contatori, TLV, dimensioni frame).

### 4. Jetpack Compose & UX di Livello Flagship
- **Ricomposizioni chirurgiche:** mai raccogliere decine di `StateFlow` ad alta frequenza alla radice `Pm3App`; usare `collectAsStateWithLifecycle()`, `distinctUntilChanged()` sui selettori, `LazyColumn` con `key` stabili e composable isolati per log live (Console, APDU, Polling).
- **Navigazione e stato resilienti:** stack esplicito per gli overlay, `BackHandler(enabled = true)` con guardia `!busy` su ogni operazione critica, persistenza delle bozze in `SavedStateHandle` (con default sicuro `active = false` per HCE dopo process death).
- **Zero stringhe hardcoded & Accessibilità:** 100% delle stringhe visibili (UI ed errori) in `values/strings.xml` e `values-it/strings.xml` con parità verificata, `contentDescription` coerenti, feedback visivo chiaro (distinguere sempre *Verificato*, *Non verificato/Avviso* ed *Errore*).

### 5. Sicurezza Applicativa, Storage & Supply Chain
- **Privilegio minimo:** `FileProvider` ristretto alle sole sottocartelle di export/cache condivisibili (mai tutta `filesDir`), zero chiavi nei log/diagnostica, validazione canonica dei path (`canonicalFile`) contro path traversal.
- **Difesa in profondità sull'Updater e sugli Import:** cap rigidi in streaming su ogni download/import con pulizia del file parziale su errore; redirect manuali con allowlist HTTPS; verifica SHA-256 obbligatoria, `applicationId`, set completo dei certificati di firma e `archiveCode > installedCode`.
- **CI/CD & Build Riproducibili:** non sporcare mai submodule git tracciati in-place; pinnare NDK e GitHub Actions a versioni/SHA immutabili; `permissions: contents: read` di default con `write` confinato al solo job di release; verifica automatica di R8, lint, unit test, parità stringhe e allineamento ELF 16 KB.

### 6. Disciplina di Testing & Delivery Incrementale
- **Test che provano davvero i guasti:** scrivere fake stateful che simulano il comportamento reale dell'hardware (password errate, ACK persi/spuri, timeout, redirect ostili, overflow buffer, race di cancellazione) — mai solo test "happy path" che passano anche con il codice rotto.
- **Piccoli batch atomici + Gate obbligatori:** un solo perimetro per volta, zero refactor non richiesti mescolati ai bugfix critici, verifica completa dei gate Gradle dopo ogni step e aggiornamento immediato di `analisi.md`, `CHANGELOG.md` e `AGENTS.md`.
