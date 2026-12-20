// Unit tests for bounded stream copying and safe dump file creation.
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.data

import com.farmacia.pm3android.nfc.Iso15693Dump
import com.farmacia.pm3android.nfc.NfcDumpSaver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

class StorageHardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun copyLimitedAllowsExactLimitAndRejectsOverflow() {
        val exact = ByteArray(1024) { 0x5A }
        val sink = ByteArrayOutputStream()
        val copied = StreamCopy.copyLimited(ByteArrayInputStream(exact), sink, maxBytes = 1024)
        assertEquals(1024L, copied)
        assertEquals(1024, sink.size())

        val tooBig = ByteArray(1025) { 0x5A }
        try {
            StreamCopy.copyLimited(ByteArrayInputStream(tooBig), ByteArrayOutputStream(), maxBytes = 1024)
            fail("Expected SizeLimitExceededException")
        } catch (e: StreamCopy.SizeLimitExceededException) {
            assertEquals(1024L, e.maxBytes)
        }
    }

    @Test
    fun dumpSaverRejectsPathTraversalAndNeverTruncatesOnCollisionExhaustion() {
        val dir = tempFolder.newFolder("dumps")
        val sample = Iso15693Dump(
            name = "Test ISO15693",
            uid = byteArrayOf(0x88.toByte(), 0x77, 0x66, 0x55, 0x00, 0x01, 0x04, 0xE0.toByte()),
            blockSize = 4,
            blocks = listOf(byteArrayOf(0x01, 0x02, 0x03, 0x04)),
        )

        try {
            NfcDumpSaver.saveToDirectory(dir = dir, name = "../escape.nfc", iso15693 = sample)
            fail("Expected IOException for path traversal")
        } catch (_: IOException) {
            // expected
        }

        val first = NfcDumpSaver.saveToDirectory(dir = dir, name = "tag-dump", iso15693 = sample)
        val second = NfcDumpSaver.saveToDirectory(dir = dir, name = "tag-dump", iso15693 = sample)
        assertEquals("tag-dump.nfc", first.dump.name)
        assertEquals("tag-dump-1.nfc", second.dump.name)
        assertTrue(first.dump.readText().contains("Flipper NFC device"))

        // Exhaustion must throw instead of truncating the last existing file.
        val sentinel = "ORIGINAL-CONTENT"
        val occupied = dir.resolve("tag-dump-2.nfc").apply { writeText(sentinel) }
        try {
            NfcDumpSaver.createExclusiveTarget(
                dir = dir,
                canonicalDir = dir.canonicalFile,
                stem = "tag-dump",
                extension = ".nfc",
                maxCollisions = 2,
            )
            fail("Expected IOException after maxCollisions")
        } catch (_: IOException) {
            assertEquals(sentinel, occupied.readText())
        }
    }
}
