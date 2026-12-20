// ViewModel for the phone-NFC NDEF Writer / Formatter Pro tool.
//
// Supports URI (https, tel:, mailto:, geo:), UTF-8 Text, Wi-Fi (WSC), vCard 3.0,
// Android App Launcher (AAR), Bluetooth OOB pairing, and Erase on any NFC Forum
// Type 1-5 tag, with mandatory read-back verification.
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.nfc

import android.app.Application
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.Tag
import android.nfc.TagLostException
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.nfc.tech.NfcA
import android.nfc.tech.NfcV
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.farmacia.pm3android.nfc.inspect.Iso15693
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

enum class NdefWriteStage {
    EDIT,
    WAITING,
    WRITING,
    WAITING_VERIFY,
    DONE,
    ERROR,
}

enum class NdefWriteError {
    TAG_LOST,
    READ_ONLY,
    NOT_SUPPORTED,
    TOO_LARGE,
    VERIFY_FAILED,
    WRITE_FAILED,
}

data class NdefWriterState(
    val visible: Boolean = false,
    val stage: NdefWriteStage = NdefWriteStage.EDIT,
    val kind: NdefWriteKind = NdefWriteKind.URI,
    val uri: String = "https://",
    val text: String = "",
    val ssid: String = "",
    val wifiPassword: String = "",
    val wifiAuth: WifiAuth = WifiAuth.WPA2_PERSONAL,
    val vcardName: String = "",
    val vcardPhone: String = "",
    val vcardEmail: String = "",
    val vcardOrg: String = "",
    val appPackage: String = "",
    val btMac: String = "",
    val btName: String = "",
    val uidHex: String = "",
    val bytesWritten: Int = 0,
    val verified: Boolean = false,
    val maxBytes: Int = 0,
    val error: NdefWriteError? = null,
) {
    val readerActive: Boolean
        get() = visible && (
            stage == NdefWriteStage.WAITING ||
                stage == NdefWriteStage.WRITING ||
                stage == NdefWriteStage.WAITING_VERIFY
            )

    val busy: Boolean
        get() = stage == NdefWriteStage.WRITING

    val canPrepare: Boolean
        get() = when (kind) {
            NdefWriteKind.URI -> uri.trim().length > 4
            NdefWriteKind.TEXT -> text.isNotBlank()
            NdefWriteKind.WIFI -> ssid.isNotBlank() &&
                (wifiAuth == WifiAuth.OPEN || wifiPassword.isNotEmpty())
            NdefWriteKind.VCARD -> vcardName.isNotBlank()
            NdefWriteKind.APP_LAUNCHER -> appPackage.trim().contains('.')
            NdefWriteKind.BLUETOOTH -> btMac.hexToBytesOrNull()?.size == 6
            NdefWriteKind.ERASE -> true
        }
}

class NdefWriterViewModel(application: Application) : AndroidViewModel(application) {

    private val stateFlow = MutableStateFlow(NdefWriterState())
    val state: StateFlow<NdefWriterState> = stateFlow

    /** Expected NDEF message bytes awaiting a second-tap verification after NdefFormatable. */
    private var pendingVerifyBytes: ByteArray? = null

    fun start() {
        stateFlow.value = NdefWriterState(visible = true, stage = NdefWriteStage.EDIT)
    }

    fun startWithTextOrUri(content: String, isUri: Boolean) {
        stateFlow.value = if (isUri) {
            NdefWriterState(visible = true, kind = NdefWriteKind.URI, uri = content)
        } else {
            NdefWriterState(visible = true, kind = NdefWriteKind.TEXT, text = content)
        }
    }

    fun close() {
        if (stateFlow.value.busy) return
        stateFlow.value = NdefWriterState()
    }

    fun setKind(kind: NdefWriteKind) {
        stateFlow.value = stateFlow.value.copy(kind = kind, error = null)
    }

    fun setUri(uri: String) {
        stateFlow.value = stateFlow.value.copy(uri = uri, error = null)
    }

    fun setText(text: String) {
        stateFlow.value = stateFlow.value.copy(text = text, error = null)
    }

    fun setSsid(ssid: String) {
        stateFlow.value = stateFlow.value.copy(ssid = ssid, error = null)
    }

    fun setWifiPassword(password: String) {
        stateFlow.value = stateFlow.value.copy(wifiPassword = password, error = null)
    }

    fun setWifiAuth(auth: WifiAuth) {
        stateFlow.value = stateFlow.value.copy(wifiAuth = auth, error = null)
    }

    fun setVcardName(v: String) {
        stateFlow.value = stateFlow.value.copy(vcardName = v, error = null)
    }

    fun setVcardPhone(v: String) {
        stateFlow.value = stateFlow.value.copy(vcardPhone = v, error = null)
    }

    fun setVcardEmail(v: String) {
        stateFlow.value = stateFlow.value.copy(vcardEmail = v, error = null)
    }

    fun setVcardOrg(v: String) {
        stateFlow.value = stateFlow.value.copy(vcardOrg = v, error = null)
    }

    fun setAppPackage(v: String) {
        stateFlow.value = stateFlow.value.copy(appPackage = v, error = null)
    }

    fun setBtMac(v: String) {
        stateFlow.value = stateFlow.value.copy(btMac = v, error = null)
    }

    fun setBtName(v: String) {
        stateFlow.value = stateFlow.value.copy(btName = v, error = null)
    }

    fun armWrite() {
        if (!stateFlow.value.canPrepare) return
        pendingVerifyBytes = null
        stateFlow.value = stateFlow.value.copy(
            stage = NdefWriteStage.WAITING,
            error = null,
            verified = false,
            uidHex = "",
        )
    }

    fun backToEdit() {
        if (stateFlow.value.busy) return
        pendingVerifyBytes = null
        stateFlow.value = stateFlow.value.copy(
            stage = NdefWriteStage.EDIT,
            error = null,
        )
    }

    fun onTag(tag: Tag) {
        val current = stateFlow.value
        if (current.stage == NdefWriteStage.WAITING_VERIFY) {
            verifyFormattedOnReTap(tag)
            return
        }
        if (current.stage != NdefWriteStage.WAITING) return
        val message = runCatching { buildMessage(current) }.getOrNull() ?: return
        val messageBytes = message.toByteArray()
        val uid = (tag.id ?: ByteArray(0)).toHexSpaced()

        stateFlow.value = current.copy(
            stage = NdefWriteStage.WRITING,
            uidHex = uid,
            error = null,
        )

        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    writeAndVerify(tag, message, messageBytes)
                }
                if (result.needsTapVerify) {
                    pendingVerifyBytes = messageBytes
                    stateFlow.value = stateFlow.value.copy(
                        stage = NdefWriteStage.WAITING_VERIFY,
                        bytesWritten = messageBytes.size,
                        maxBytes = result.maxBytes,
                        verified = false,
                        error = null,
                    )
                } else {
                    pendingVerifyBytes = null
                    stateFlow.value = stateFlow.value.copy(
                        stage = NdefWriteStage.DONE,
                        bytesWritten = messageBytes.size,
                        maxBytes = result.maxBytes,
                        verified = result.verified,
                        error = null,
                    )
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: NdefWriteFailure) {
                pendingVerifyBytes = null
                stateFlow.value = stateFlow.value.copy(
                    stage = NdefWriteStage.ERROR,
                    maxBytes = t.maxBytes,
                    bytesWritten = messageBytes.size,
                    error = t.code,
                )
            } catch (_: TagLostException) {
                pendingVerifyBytes = null
                stateFlow.value = stateFlow.value.copy(
                    stage = NdefWriteStage.ERROR,
                    error = NdefWriteError.TAG_LOST,
                )
            } catch (_: Throwable) {
                pendingVerifyBytes = null
                stateFlow.value = stateFlow.value.copy(
                    stage = NdefWriteStage.ERROR,
                    error = NdefWriteError.WRITE_FAILED,
                )
            }
        }
    }

    private fun verifyFormattedOnReTap(tag: Tag) {
        val expected = pendingVerifyBytes ?: return
        val uid = (tag.id ?: ByteArray(0)).toHexSpaced()
        stateFlow.value = stateFlow.value.copy(
            stage = NdefWriteStage.WRITING,
            uidHex = uid,
            error = null,
        )
        viewModelScope.launch {
            try {
                val maxSize = withContext(Dispatchers.IO) {
                    val ndef = Ndef.get(tag)
                        ?: throw NdefWriteFailure(NdefWriteError.VERIFY_FAILED)
                    ndef.connect()
                    try {
                        val readBack = runCatching { ndef.ndefMessage?.toByteArray() }.getOrNull()
                        if (readBack == null || !readBack.contentEquals(expected)) {
                            throw NdefWriteFailure(NdefWriteError.VERIFY_FAILED, ndef.maxSize)
                        }
                        ndef.maxSize
                    } finally {
                        runCatching { ndef.close() }
                    }
                }
                pendingVerifyBytes = null
                stateFlow.value = stateFlow.value.copy(
                    stage = NdefWriteStage.DONE,
                    bytesWritten = expected.size,
                    maxBytes = maxSize,
                    verified = true,
                    error = null,
                )
            } catch (t: CancellationException) {
                throw t
            } catch (t: NdefWriteFailure) {
                pendingVerifyBytes = null
                stateFlow.value = stateFlow.value.copy(
                    stage = NdefWriteStage.ERROR,
                    maxBytes = t.maxBytes,
                    bytesWritten = expected.size,
                    error = t.code,
                )
            } catch (_: TagLostException) {
                stateFlow.value = stateFlow.value.copy(
                    stage = NdefWriteStage.WAITING_VERIFY,
                    error = null,
                )
            } catch (_: Throwable) {
                pendingVerifyBytes = null
                stateFlow.value = stateFlow.value.copy(
                    stage = NdefWriteStage.ERROR,
                    error = NdefWriteError.VERIFY_FAILED,
                )
            }
        }
    }

    private fun buildMessage(state: NdefWriterState): NdefMessage {
        val record = when (state.kind) {
            NdefWriteKind.URI -> NdefRecord(
                NdefRecord.TNF_WELL_KNOWN,
                NdefRecord.RTD_URI,
                ByteArray(0),
                NdefBuilder.buildUriPayload(state.uri),
            )
            NdefWriteKind.TEXT -> NdefRecord(
                NdefRecord.TNF_WELL_KNOWN,
                NdefRecord.RTD_TEXT,
                ByteArray(0),
                NdefBuilder.buildTextPayload(state.text),
            )
            NdefWriteKind.WIFI -> NdefRecord.createMime(
                NdefBuilder.MIME_WIFI_WSC,
                NdefBuilder.buildWifiWscPayload(state.ssid, state.wifiPassword, state.wifiAuth),
            )
            NdefWriteKind.VCARD -> NdefRecord.createMime(
                NdefBuilder.MIME_VCARD,
                NdefBuilder.buildVCardPayload(
                    name = state.vcardName,
                    phone = state.vcardPhone,
                    email = state.vcardEmail,
                    org = state.vcardOrg,
                ),
            )
            NdefWriteKind.APP_LAUNCHER -> NdefRecord.createApplicationRecord(state.appPackage.trim())
            NdefWriteKind.BLUETOOTH -> NdefRecord.createMime(
                NdefBuilder.MIME_BT_OOB,
                NdefBuilder.buildBluetoothOobPayload(state.btMac, state.btName),
            )
            NdefWriteKind.ERASE -> NdefRecord(
                NdefRecord.TNF_EMPTY,
                ByteArray(0),
                ByteArray(0),
                ByteArray(0),
            )
        }
        return NdefMessage(arrayOf(record))
    }

    private class WriteResult(
        val verified: Boolean,
        val maxBytes: Int,
        val needsTapVerify: Boolean = false,
    )

    private class NdefWriteFailure(val code: NdefWriteError, val maxBytes: Int = 0) : Exception()

    private fun writeAndVerify(tag: Tag, message: NdefMessage, expectedBytes: ByteArray): WriteResult {
        val ndef = Ndef.get(tag)
        if (ndef != null) {
            ndef.connect()
            try {
                if (!ndef.isWritable) {
                    throw NdefWriteFailure(NdefWriteError.READ_ONLY, ndef.maxSize)
                }
                if (ndef.maxSize > 0 && expectedBytes.size > ndef.maxSize) {
                    throw NdefWriteFailure(NdefWriteError.TOO_LARGE, ndef.maxSize)
                }
                ndef.writeNdefMessage(message)
                val readBack = runCatching { ndef.ndefMessage?.toByteArray() }.getOrNull()
                val matches = readBack != null && readBack.contentEquals(expectedBytes)
                if (!matches) {
                    throw NdefWriteFailure(NdefWriteError.VERIFY_FAILED, ndef.maxSize)
                }
                return WriteResult(verified = true, maxBytes = ndef.maxSize)
            } finally {
                runCatching { ndef.close() }
            }
        }

        val formatable = NdefFormatable.get(tag)
            ?: throw NdefWriteFailure(NdefWriteError.NOT_SUPPORTED)
        formatable.connect()
        try {
            formatable.format(message)
        } finally {
            runCatching { formatable.close() }
        }
        // Android's Tag.techList is immutable from discovery time, so Ndef.get(tag)
        // on the same Tag instance is always null after format(). Verify via the
        // raw tech already present on the Tag when possible, or ask for a second
        // tap so the newly formatted NDEF tech can be read back and verified.
        if (verifyFormattedViaRawTech(tag, expectedBytes)) {
            return WriteResult(verified = true, maxBytes = 0)
        }
        return WriteResult(verified = false, maxBytes = 0, needsTapVerify = true)
    }

    private fun verifyFormattedViaRawTech(tag: Tag, expectedBytes: ByteArray): Boolean {
        val neededBytes = expectedBytes.size + 16
        NfcA.get(tag)?.let { nfcA ->
            val ok = runCatching {
                nfcA.connect()
                try {
                    val out = ByteArrayOutputStream()
                    var page = 4
                    while (out.size() < neededBytes && page < 252) {
                        val chunk = nfcA.transceive(byteArrayOf(0x30, page.toByte()))
                        if (chunk == null || chunk.size < 16) break
                        out.write(chunk, 0, 16)
                        page += 4
                    }
                    NdefFormatVerifier.containsNdefTlv(out.toByteArray(), expectedBytes)
                } finally {
                    runCatching { nfcA.close() }
                }
            }.getOrDefault(false)
            if (ok) return true
        }
        NfcV.get(tag)?.let { nfcV ->
            val ok = runCatching {
                nfcV.connect()
                try {
                    val out = ByteArrayOutputStream()
                    var block = 0
                    while (out.size() < neededBytes + 8 && block < 256) {
                        val resp = nfcV.transceive(Iso15693.readAnyBlock(block))
                        val data = resp?.let(Iso15693::parseBlockData) ?: break
                        out.write(data)
                        block++
                    }
                    val mem = out.toByteArray()
                    // Skip the 4-byte or 8-byte Type 5 Capability Container at block 0.
                    val startOffset = when {
                        mem.size >= 8 && (mem[0].toInt() and 0xFF) == 0xE2 && mem[2].toInt() == 0 -> 8
                        mem.size >= 4 && ((mem[0].toInt() and 0xFF) == 0xE1 || (mem[0].toInt() and 0xFF) == 0xE2) -> 4
                        else -> 0
                    }
                    NdefFormatVerifier.containsNdefTlv(
                        mem.copyOfRange(startOffset, mem.size),
                        expectedBytes,
                    )
                } finally {
                    runCatching { nfcV.close() }
                }
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }
}

internal object NdefFormatVerifier {

    /**
     * Scans NFC Forum Type 2 / Type 5 TLV memory for an NDEF Message TLV (0x03)
     * whose payload matches [expectedNdef] byte-for-byte.
     */
    fun containsNdefTlv(memory: ByteArray, expectedNdef: ByteArray): Boolean {
        var i = 0
        while (i < memory.size) {
            val tag = memory[i].toInt() and 0xFF
            i++
            when (tag) {
                0x00 -> continue // NULL TLV
                0xFE -> return false // Terminator TLV
            }
            if (i >= memory.size) return false
            val firstLen = memory[i].toInt() and 0xFF
            i++
            val length = if (firstLen == 0xFF) {
                if (i + 1 >= memory.size) return false
                val len = ((memory[i].toInt() and 0xFF) shl 8) or (memory[i + 1].toInt() and 0xFF)
                i += 2
                len
            } else {
                firstLen
            }
            if (length < 0 || i + length > memory.size) return false
            if (tag == 0x03) {
                val payload = memory.copyOfRange(i, i + length)
                return payload.contentEquals(expectedNdef)
            }
            i += length
        }
        return false
    }
}
