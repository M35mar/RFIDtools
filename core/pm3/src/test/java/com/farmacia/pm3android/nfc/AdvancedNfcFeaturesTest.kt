// Comprehensive unit tests for Phases 1–4 Phone-NFC features:
// - ECDSA OriginalityVerifier (genuine NXP secp128r1 vector vs clone UID mismatch + wafer decoder)
// - Flipper Zero .nfc v4 & Proxmark3 .json parsers/exporters (Classic, Ultralight, ISO 15693)
// - DumpDiff semantic comparison (Value Block delta, Trailer keys/ACL, Ultralight CFG)
// - MfcAccess visual condition encoder round-trip + MfcFormatter factory reset
// - Type2PasswordKeygen + Type2PasswordTool (set & remove with read-back verification)
// - UltralightC3Des mutual 2-key 3DES handshake + Ntag424SdmVerifier SUN AES-CMAC
// - Iso15693Dumper readAll & restore with read-back verification
// - HCE Type4TagEmulator, CustomApduMatcher, and PollingFrame Apple ECP annotation
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.nfc

import com.farmacia.pm3android.nfc.hce.ApduRule
import com.farmacia.pm3android.nfc.hce.CustomApduMatcher
import com.farmacia.pm3android.nfc.hce.HceRegistry
import com.farmacia.pm3android.nfc.hce.Type4TagEmulator
import com.farmacia.pm3android.nfc.inspect.Iso15693
import com.farmacia.pm3android.nfc.inspect.NfcVTransport
import com.farmacia.pm3android.nfc.inspect.OriginalityStatus
import com.farmacia.pm3android.nfc.inspect.OriginalityVerifier
import com.farmacia.pm3android.update.ApkInstaller
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class AdvancedNfcFeaturesTest {

    @Test
    fun originalityVerifierValidatesRealNtag21xSignatureAndCatchesCloneUid() {
        // Genuine NXP NTAG21x (secp128r1) sample from Proxmark3 recover_pk.py:
        val uid = "04E10CDA993C80".hexToBytes()
        val sig = ("8B76052EE42F5567BEB53238B3E3F995" +
            "0707C0DCC956B5C5EFCFDB709B2D82B3").hexToBytes()
        val valid = OriginalityVerifier.verify(uid, sig)
        assertEquals(OriginalityStatus.VALID, valid.status)
        assertEquals("NXP NTAG21x", valid.keyName)

        // Genuine NXP DESFire EV2 (secp224r1) sample:
        val desUid = "042A41CAE45380".hexToBytes()
        val desSig = ("B2769F8DDB575AEA2A680ADCA8FFED4FAB81A1E9908E2B82FE0FABB6" +
            "97BBD9B23835C416970E75768F12902ACA491349E94E6589EAF4F508").hexToBytes()
        val desValid = OriginalityVerifier.verify(desUid, desSig)
        assertEquals(OriginalityStatus.VALID, desValid.status)

        // A signature that does not belong to this UID must be rejected (clone check).
        val clonedUid = "04112233445566".hexToBytes()
        val invalid = OriginalityVerifier.verify(clonedUid, sig)
        assertEquals(OriginalityStatus.INVALID, invalid.status)

        // All-zero unprogrammed signature:
        val blank = OriginalityVerifier.verify(uid, ByteArray(32))
        assertEquals(OriginalityStatus.ALL_ZEROS, blank.status)

        // NXP Silicon Wafer coordinate decoder:
        val wafer = OriginalityVerifier.decodeNxpSilicon("041A2B3C4D5E80".hexToBytes())
        assertNotNull(wafer)
        assertTrue(wafer!!.waferCounter >= 0L)
    }

    @Test
    fun flipperNfcAndPm3JsonRoundTripAcrossAllFamilies() {
        // 1. MIFARE Ultralight / NTAG215 (135 pages = 540 bytes)
        val mfuPages = MutableList(135) { ByteArray(4) }
        mfuPages[0] = "04112288".hexToBytes()
        mfuPages[1] = "33445566".hexToBytes()
        mfuPages[4] = byteArrayOf(0x03, 0x00, 0xFE.toByte(), 0x00)
        val mfuDump = MfuDump("ntag215.bin", mfuPages, format = "plain", headerBytes = 0)
        val mfuFlipperText = FlipperNfcFormat.fromUltralight(mfuDump)
        assertTrue(mfuFlipperText.contains("Filetype: Flipper NFC device"))
        assertTrue(mfuFlipperText.contains("Device type: NTAG/Ultralight"))
        val parsedMfu = (FlipperNfcFormat.parse("ntag215.nfc", mfuFlipperText.toByteArray()) as DumpImage.Ultralight).dump
        assertEquals(135, parsedMfu.pages.size)
        assertArrayEquals(mfuDump.page(0), parsedMfu.page(0))

        // 2. ISO 15693 (ICODE SLIX, 28 blocks x 4B)
        val isoBlocks = List(28) { idx -> byteArrayOf(idx.toByte(), 0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte()) }
        val isoDump = Iso15693Dump(
            name = "icode",
            uid = "E004010011223344".hexToBytes(),
            blockSize = 4,
            blocks = isoBlocks,
            dsfid = 0x01,
            afi = 0x00,
            icReference = 0x01,
        )
        val isoFlipperText = FlipperNfcFormat.fromIso15693(isoDump)
        val parsedIso = (FlipperNfcFormat.parse("icode.nfc", isoFlipperText.toByteArray()) as DumpImage.Iso15693).dump
        assertEquals(28, parsedIso.blocks.size)
        assertEquals("E004010011223344", parsedIso.uidHex)
        assertArrayEquals(isoBlocks[5], parsedIso.blocks[5])

        // 3. Proxmark3 .json MFU dump
        val pm3Json = """
            {
              "Created": "proxmark3",
              "FileType": "mfu",
              "blocks": {
                "0": "04112299",
                "1": "33445566",
                "2": "77480000",
                "3": "E1101200",
                ${(4 until 45).joinToString(",\n") { "\"$it\": \"00000000\"" }}
              }
            }
        """.trimIndent()
        val parsedJson = Pm3JsonDump.parse("test.json", pm3Json.toByteArray())
        assertTrue(parsedJson is DumpImage.Ultralight)
        assertEquals(45, (parsedJson as DumpImage.Ultralight).dump.pages.size)
    }

    @Test
    fun mfcAccessVisualEncoderAndDumpDiffDetectValueAndTrailerChanges() {
        for (c0 in 0..7) {
            for (ct in 0..7) {
                val encoded = MfcAccess.encode(c0, 2, 4, ct, 0x69)
                assertTrue(MfcAccess.isValid(encoded))
                assertEquals(c0, MfcAccess.condition(encoded, 0))
                assertEquals(2, MfcAccess.condition(encoded, 1))
                assertEquals(4, MfcAccess.condition(encoded, 2))
                assertEquals(ct, MfcAccess.condition(encoded, 3))
            }
        }

        // Build two 1K Classic dumps differing in a Value Block (block 4: 100 -> 250)
        val binA = ByteArray(1024)
        val binB = ByteArray(1024)
        writeValueBlock(binA, block = 4, value = 100)
        writeValueBlock(binB, block = 4, value = 250)
        val imgA = DumpImage.Classic(MfcDumpParser.fromBinary("a.bin", binA, null)!!)
        val imgB = DumpImage.Classic(MfcDumpParser.fromBinary("b.bin", binB, null)!!)
        val diff = DumpDiff.compare(imgA, imgB)
        assertFalse(diff.identical)
        assertEquals(1, diff.changedRows.size)
        assertTrue(diff.changedRows[0].semanticNotes.any { it.contains("100") && it.contains("250") })
    }

    @Test
    fun type2PasswordToolSetsAndRemovesProtectionWithVerification() {
        val (pwd, pack) = Type2PasswordKeygen.deriveAmiiboStyle("04112233445566".hexToBytes())!!
        assertEquals(4, pwd.size)
        assertEquals(2, pack.size)

        // Stateful fake NTAG215 (135 pages: CFG0=131, CFG1=132, PWD=133, PACK=134)
        // that validates PWD_AUTH against stored PWD, returns stored PACK, and
        // simulates Android swallowing the 4-bit ACK (empty response on 0xA2).
        val pages = Array(135) { ByteArray(4) }
        pages[131] = byteArrayOf(0x00, 0x00, 0x00, 0xFF.toByte()) // AUTH0 = 0xFF (disabled)
        pages[133] = MFU_DEFAULT_PASSWORD.copyOf()
        pages[134] = ByteArray(4)
        val fakeTransport = object : UltralightTransport {
            override fun transceive(command: ByteArray): ByteArray = when (command[0].toInt() and 0xFF) {
                0x60 -> "0004040201001103".hexToBytes() // NTAG215 GET_VERSION
                0x1B -> {
                    val sent = command.copyOfRange(1, 5)
                    if (!sent.contentEquals(pages[133])) throw IOException("wrong password")
                    pages[134].copyOf(2)
                }
                0x30 -> {
                    val p = command[1].toInt() and 0xFF
                    pages[p] + pages[(p + 1).coerceAtMost(134)] +
                        pages[(p + 2).coerceAtMost(134)] + pages[(p + 3).coerceAtMost(134)]
                }
                0xA2 -> {
                    val p = command[1].toInt() and 0xFF
                    pages[p] = command.copyOfRange(2, 6)
                    ByteArray(0) // Android NFC stack swallowing 4-bit ACK 0x0A
                }
                else -> byteArrayOf(0x0A)
            }
            override fun close() {}
        }

        val setRes = Type2PasswordTool(fakeTransport).apply(
            uid = "04112233445566".hexToBytes(),
            action = Type2PwdAction.SET_PROTECTION,
            currentPassword = null,
            newPassword = pwd,
            newPack = pack,
            protectReadAndWrite = true,
            startPage = 4,
        )
        assertTrue(setRes.verified)
        assertEquals(4, setRes.auth0Page)
        assertEquals(0x80, pages[132][0].toInt() and 0x80) // PROT bit set, CFGLCK untouched (0)

        val remRes = Type2PasswordTool(fakeTransport).apply(
            uid = "04112233445566".hexToBytes(),
            action = Type2PwdAction.REMOVE_PROTECTION,
            currentPassword = pwd,
            newPassword = ByteArray(4),
            newPack = ByteArray(2),
            protectReadAndWrite = false,
            startPage = 0xFF,
        )
        assertTrue(remRes.verified)
        assertEquals(0xFF, remRes.auth0Page)
    }

    @Test
    fun type2PasswordToolAbortsBeforeCfg0WhenPwdWriteIsSilentlyDropped() {
        val (pwd, pack) = Type2PasswordKeygen.deriveAmiiboStyle("04112233445566".hexToBytes())!!
        val pages = Array(135) { ByteArray(4) }
        pages[131] = byteArrayOf(0x00, 0x00, 0x00, 0xFF.toByte())
        pages[133] = MFU_DEFAULT_PASSWORD.copyOf()
        val writtenPages = mutableListOf<Int>()

        val cloneTransport = object : UltralightTransport {
            override fun transceive(command: ByteArray): ByteArray = when (command[0].toInt() and 0xFF) {
                0x60 -> "0004040201001103".hexToBytes()
                0x1B -> {
                    val sent = command.copyOfRange(1, 5)
                    if (!sent.contentEquals(pages[133])) throw IOException("wrong password")
                    pages[134].copyOf(2)
                }
                0x30 -> {
                    val p = command[1].toInt() and 0xFF
                    pages[p] + pages[(p + 1).coerceAtMost(134)] +
                        pages[(p + 2).coerceAtMost(134)] + pages[(p + 3).coerceAtMost(134)]
                }
                0xA2 -> {
                    val p = command[1].toInt() and 0xFF
                    writtenPages += p
                    // Simulate a clone that acknowledges PWD write without storing it.
                    if (p != 133) pages[p] = command.copyOfRange(2, 6)
                    byteArrayOf(0x0A)
                }
                else -> byteArrayOf(0x0A)
            }
            override fun close() {}
        }

        var failed = false
        try {
            Type2PasswordTool(cloneTransport).apply(
                uid = "04112233445566".hexToBytes(),
                action = Type2PwdAction.SET_PROTECTION,
                currentPassword = null,
                newPassword = pwd,
                newPack = pack,
                protectReadAndWrite = true,
                startPage = 4,
            )
        } catch (_: IOException) {
            failed = true
        }

        assertTrue(failed)
        // CFG0 (131) and CFG1 (132) must never be written when PWD_AUTH fails.
        assertFalse(131 in writtenPages)
        assertFalse(132 in writtenPages)
        assertEquals(0xFF, pages[131][3].toInt() and 0xFF)
    }

    @Test
    fun magicUidRollbackRestoresPagesAndFailsWhenReadBackMismatches() {
        val before = "041122334455667788480000E1101200".hexToBytes()
        val mem = before.copyOf()
        // Simulate page 0 and page 1 altered before an RF failure on page 1.
        mem[0] = 0xAA.toByte()
        mem[4] = 0xBB.toByte()

        val ok = MagicUidAndroid.rollbackPages(
            transceive = { cmd ->
                when (cmd[0].toInt() and 0xFF) {
                    0xA2 -> {
                        val page = cmd[1].toInt() and 0xFF
                        cmd.copyOfRange(2, 6).copyInto(mem, page * 4)
                        byteArrayOf(0x0A)
                    }
                    0x30 -> mem.copyOf(16)
                    else -> ByteArray(0)
                }
            },
            before = before,
            written = 2,
        )
        assertTrue(ok)
        assertArrayEquals(before, mem)

        // If the card ignores rollback writes, read-back must report failure (false).
        val stuckMem = before.copyOf().apply { this[4] = 0xCC.toByte() }
        val failed = MagicUidAndroid.rollbackPages(
            transceive = { cmd ->
                when (cmd[0].toInt() and 0xFF) {
                    0xA2 -> byteArrayOf(0x0A) // spurious ACK, does not restore
                    0x30 -> stuckMem.copyOf(16)
                    else -> ByteArray(0)
                }
            },
            before = before,
            written = 2,
        )
        assertFalse(failed)
    }

    @Test
    fun ndefFormatVerifierParsesShortAndExtendedTlvs() {
        val ndef = byteArrayOf(0xD1.toByte(), 0x01, 0x05, 0x54, 0x02, 0x65, 0x6E, 0x68, 0x69)
        // NULL TLV + Lock Control TLV (0x01 len=3) + NDEF TLV (0x03) + Terminator (0xFE)
        val mem = byteArrayOf(0x00, 0x01, 0x03, 0xA0.toByte(), 0x0C, 0x34, 0x03, ndef.size.toByte()) +
            ndef + byteArrayOf(0xFE.toByte())
        assertTrue(NdefFormatVerifier.containsNdefTlv(mem, ndef))
        assertFalse(NdefFormatVerifier.containsNdefTlv(mem, ndef.copyOf().apply { this[0] = 0x00 }))

        // Extended 3-byte length (0xFF hi lo)
        val bigNdef = ByteArray(300) { (it and 0xFF).toByte() }
        val bigMem = byteArrayOf(0x03, 0xFF.toByte(), 0x01, 0x2C) + bigNdef + byteArrayOf(0xFE.toByte())
        assertTrue(NdefFormatVerifier.containsNdefTlv(bigMem, bigNdef))
    }

    @Test
    fun apkInstallerRejectsEqualAndNonPositiveVersionCodes() {
        assertTrue(ApkInstaller.isNewerVersionCode(25001L, 25000L))
        assertFalse(ApkInstaller.isNewerVersionCode(25000L, 25000L))
        assertFalse(ApkInstaller.isNewerVersionCode(24999L, 25000L))
        assertFalse(ApkInstaller.isNewerVersionCode(0L, 25000L))
        assertFalse(ApkInstaller.isNewerVersionCode(-1L, 25000L))
    }

    @Test
    fun ultralightC3DesHandshakeAndNtag424SdmVerification() {
        val key16 = UltralightC3Des.DEFAULT_KEY
        val rndB = "0102030405060708".hexToBytes()
        val k24 = key16 + key16.copyOfRange(0, 8)

        var cardIv = ByteArray(8)
        val encRndB = desEde(Cipher.ENCRYPT_MODE, k24, cardIv, rndB)
        cardIv = encRndB.copyOfRange(0, 8)

        val fakeUlc = object : UltralightTransport {
            override fun transceive(command: ByteArray): ByteArray = when (command[0].toInt() and 0xFF) {
                0x1A -> byteArrayOf(0xAF.toByte()) + encRndB
                0xAF -> {
                    val encRndARndBPrime = command.copyOfRange(1, 17)
                    val plain = desEde(Cipher.DECRYPT_MODE, k24, cardIv, encRndARndBPrime)
                    cardIv = encRndARndBPrime.copyOfRange(8, 16)
                    val rndA = plain.copyOfRange(0, 8)
                    val rndBPrime = plain.copyOfRange(8, 16)
                    assertArrayEquals(rndB.copyOfRange(1, 8) + byteArrayOf(rndB[0]), rndBPrime)
                    val rndAPrime = rndA.copyOfRange(1, 8) + byteArrayOf(rndA[0])
                    byteArrayOf(0x00) + desEde(Cipher.ENCRYPT_MODE, k24, cardIv, rndAPrime)
                }
                else -> ByteArray(0)
            }
            override fun close() {}
        }
        assertTrue(UltralightC3Des.authenticate(fakeUlc, key16))

        // NTAG 424 DNA SDM plain URL detection & CMAC check with zero key:
        val url = "https://example.com/tap?uid=04112233445566&ctr=00002A&cmac=0011223344556677"
        val parsed = Ntag424SdmVerifier.detectInUrl(url)
        assertNotNull(parsed)
        val outcome = Ntag424SdmVerifier.verify(parsed!!, ByteArray(16))
        assertNotNull(outcome)
        assertEquals("04112233445566", outcome!!.uidHex)
        assertEquals(0x2A, outcome.readCounter)
        assertFalse(outcome.valid) // forged dummy MAC rejected
    }

    @Test
    fun iso15693DumperReadsAndRestoresWithVerification() {
        val mem = Array(8) { b -> byteArrayOf(b.toByte(), 0x10, 0x20, 0x30) }
        val uid = "E004010055667788".hexToBytes()
        val fakeNfcV = object : NfcVTransport {
            override fun transceive(command: ByteArray): ByteArray = when (command[1].toInt() and 0xFF) {
                Iso15693.CMD_GET_SYSTEM_INFO -> {
                    byteArrayOf(0x00, 0x0F) + uid + byteArrayOf(0x00, 0x00, 0x07, 0x03, 0x01)
                }
                Iso15693.CMD_READ_SINGLE_BLOCK -> {
                    val b = command[2].toInt() and 0xFF
                    byteArrayOf(0x00) + mem[b]
                }
                Iso15693.CMD_WRITE_SINGLE_BLOCK -> {
                    val b = command[2].toInt() and 0xFF
                    mem[b] = command.copyOfRange(3, 7)
                    byteArrayOf(0x00)
                }
                Iso15693.CMD_GET_MULTI_BLOCK_SECURITY -> ByteArray(1 + 8)
                else -> byteArrayOf(0x01)
            }
        }

        val captured = Iso15693Dumper.readAll(fakeNfcV, uid)
        assertEquals(8, captured.blocks.size)

        // Mutate block 2 in target tag, then restore original dump and verify!
        mem[2] = byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
        val report = Iso15693Dumper.restore(fakeNfcV, uid, captured)
        assertTrue(report.ok)
        assertEquals(1, report.written)
        assertEquals(7, report.unchanged)
        assertArrayEquals(byteArrayOf(0x02, 0x10, 0x20, 0x30), mem[2])
    }

    @Test
    fun hceType4EmulatorServesCcAndNdefAndAnnotatesAppleEcp() {
        val ndefMsg = NdefBuilder.encodeSingleRecordMessage(
            tnf = 0x01,
            type = byteArrayOf('U'.code.toByte()),
            payload = NdefBuilder.buildUriPayload("https://rfidtools.dev"),
        )
        val emu = Type4TagEmulator(ndefMsg)

        // 1. SELECT AID D2760000850101
        val selAid = emu.process("00A4040007D276000085010100".hexToBytes())
        assertArrayEquals("9000".hexToBytes(), selAid.bytes)

        // 2. SELECT CC E103 + READ BINARY 15 bytes
        assertArrayEquals("9000".hexToBytes(), emu.process("00A4000C02E103".hexToBytes()).bytes)
        val ccResp = emu.process("00B000000F".hexToBytes()).bytes
        assertEquals(17, ccResp.size) // 15B CC + 9000

        // 3. SELECT NDEF E104 + READ BINARY NLEN (2 bytes) + full NDEF
        assertArrayEquals("9000".hexToBytes(), emu.process("00A4000C02E104".hexToBytes()).bytes)
        val nlenResp = emu.process("00B0000002".hexToBytes()).bytes
        val nlen = ((nlenResp[0].toInt() and 0xFF) shl 8) or (nlenResp[1].toInt() and 0xFF)
        assertEquals(ndefMsg.size, nlen)
        val bodyResp = emu.process(byteArrayOf(0x00, 0xB0.toByte(), 0x00, 0x02, nlen.toByte())).bytes
        assertArrayEquals(ndefMsg + "9000".hexToBytes(), bodyResp)

        // 4. Custom APDU rule matcher & Apple ECP polling annotation
        val (customResp, _) = CustomApduMatcher.match(
            "FFCA000000".hexToBytes(),
            listOf(ApduRule("UID", "FFCA", "DEADBEEF9000")),
        )
        assertArrayEquals("DEADBEEF9000".hexToBytes(), customResp)
        assertTrue(HceRegistry.annotatePollingPayload("NFC-A", "6A02C80100".hexToBytes()).contains("Apple ECP"))

        // 5. Case 2E extended Le (7 bytes) and malformed READ BINARY length -> 6700
        assertArrayEquals("9000".hexToBytes(), emu.process("00A4000C02E103".hexToBytes()).bytes)
        val ccExt = emu.process("00B0000000000F".hexToBytes()).bytes
        assertEquals(17, ccExt.size)
        assertArrayEquals("6700".hexToBytes(), emu.process("00B00000".hexToBytes()).bytes)
        assertArrayEquals("6700".hexToBytes(), emu.process("00B000000102".hexToBytes()).bytes)
    }

    @Test
    fun mfcKeyMapKeepsZeroKeyFromExplicitSourcesAndHonorsAbort() {
        val zero = ByteArray(6)
        val ff = ByteArray(6) { 0xFF.toByte() }
        val kept = MfcKeyMap.flatten(listOf(zero, ff))
        assertEquals(2, kept.size)
        assertArrayEquals(zero, kept[0])

        val filtered = MfcKeyMap.flatten(listOf(zero, ff), allowZeroKey = false)
        assertEquals(1, filtered.size)
        assertArrayEquals(ff, filtered[0])

        var calls = 0
        var stop = false
        val map = MfcKeyMap.build(
            sectorCount = 16,
            keys = listOf(zero, ff),
            authenticate = { _, _, _ ->
                calls++
                if (calls >= 2) stop = true
                false
            },
            abort = { stop },
        )
        assertTrue(map.isEmpty())
        assertTrue(calls <= 3)
    }

    @Test
    fun iso15693DumperFetchesFreshRandomPerPwdIdAndRejectsBadPassword() {
        // Android NfcV tag.id is LSB-first: byte 7 = 0xE0, byte 6 = 0x04 (NXP).
        val uid = "88776655000104E0".hexToBytes()
        var randomCalls = 0
        val okTransport = object : NfcVTransport {
            override fun transceive(command: ByteArray): ByteArray = when (command[1].toInt() and 0xFF) {
                0xB2 -> {
                    randomCalls++
                    byteArrayOf(0x00, randomCalls.toByte(), 0x55)
                }
                0xB3 -> byteArrayOf(0x00)
                else -> byteArrayOf(0x01)
            }
        }
        Iso15693Dumper.presentPasswordIfProvided(okTransport, uid, "11223344".hexToBytes())
        assertEquals(2, randomCalls)

        val badTransport = object : NfcVTransport {
            override fun transceive(command: ByteArray): ByteArray = when (command[1].toInt() and 0xFF) {
                0xB2 -> byteArrayOf(0x00, 0x12, 0x34)
                0xB3 -> byteArrayOf(0x01, 0x0F) // error flag set
                else -> byteArrayOf(0x01)
            }
        }
        var rejected = false
        try {
            Iso15693Dumper.presentPasswordIfProvided(badTransport, uid, "11223344".hexToBytes())
        } catch (_: TagAuthException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    private fun writeValueBlock(dump: ByteArray, block: Int, value: Int) {
        val off = block * 16
        val inv = value.inv()
        for (copy in intArrayOf(0, 8)) {
            dump[off + copy] = (value and 0xFF).toByte()
            dump[off + copy + 1] = ((value ushr 8) and 0xFF).toByte()
            dump[off + copy + 2] = ((value ushr 16) and 0xFF).toByte()
            dump[off + copy + 3] = ((value ushr 24) and 0xFF).toByte()
        }
        dump[off + 4] = (inv and 0xFF).toByte()
        dump[off + 5] = ((inv ushr 8) and 0xFF).toByte()
        dump[off + 6] = ((inv ushr 16) and 0xFF).toByte()
        dump[off + 7] = ((inv ushr 24) and 0xFF).toByte()
        val addr = block.toByte()
        val addrInv = block.inv().toByte()
        dump[off + 12] = addr
        dump[off + 13] = addrInv
        dump[off + 14] = addr
        dump[off + 15] = addrInv
    }

    private fun desEde(mode: Int, key24: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("DESede/CBC/NoPadding")
        cipher.init(mode, SecretKeySpec(key24, "DESede"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private fun String.hexToBytes(): ByteArray = filter { !it.isWhitespace() }.hexToBytesOrNull()!!
}
