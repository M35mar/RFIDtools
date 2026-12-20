// Dump writing shared by the "Leggi e salva dump" flow and the inspector.
// Both capture with the same engines, so the file layout, the key file pairing
// and the never-overwrite rule live here once.
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.nfc

import android.content.Context
import com.farmacia.pm3android.R
import com.farmacia.pm3android.pm3.Pm3Resources
import java.io.File
import java.io.IOException

/** The files a dump produced: the `.bin` and, for Classic, the key file. */
class SavedDump(val dump: File, val keyFile: File?)

object NfcDumpSaver {

    private const val MAX_COLLISIONS = 1_000

    /**
     * Writes a complete capture to the app home folder. The name must already
     * be valid, as returned by [MfuDumpFiles.fileName]; a collision gets the
     * usual `-1`, `-2` suffix. The key file is written only when every Key B
     * was proven, so a restore never writes zeroes over the card.
     */
    fun save(
        context: Context,
        name: String,
        classic: MfcCapture? = null,
        ultralight: MfuCapture? = null,
        pages: List<ByteArray>? = null,
        iso15693: Iso15693Dump? = null,
        saveKeys: Boolean = true,
    ): SavedDump = saveToDirectory(
        dir = Pm3Resources.home(context),
        name = name,
        classic = classic,
        ultralight = ultralight,
        pages = pages,
        iso15693 = iso15693,
        saveKeys = saveKeys,
        noFreeNameMessage = { fileName ->
            context.getString(R.string.error_no_free_filename, fileName)
        },
    )

    internal fun saveToDirectory(
        dir: File,
        name: String,
        classic: MfcCapture? = null,
        ultralight: MfuCapture? = null,
        pages: List<ByteArray>? = null,
        iso15693: Iso15693Dump? = null,
        saveKeys: Boolean = true,
        noFreeNameMessage: (String) -> String = { "No free filename for $it" },
    ): SavedDump {
        require(listOfNotNull(classic, ultralight, pages, iso15693).size == 1) {
            "exactly one capture to save"
        }
        dir.mkdirs()
        val canonicalDir = dir.canonicalFile
        val normalizedBinName = MfuDumpFiles.fileName(name)
            ?: throw IOException("Invalid dump file name: $name")

        if (iso15693 != null) {
            val baseStem = normalizedBinName.removeSuffix(".bin").removeSuffix(".nfc")
            val target = createExclusiveTarget(
                dir = dir,
                canonicalDir = canonicalDir,
                stem = baseStem,
                extension = ".nfc",
                noFreeNameMessage = noFreeNameMessage,
            )
            try {
                target.writeText(FlipperNfcFormat.fromIso15693(iso15693), Charsets.UTF_8)
            } catch (t: Throwable) {
                target.delete()
                throw t
            }
            return SavedDump(target, null)
        }
        if (classic != null) {
            val dump = MfuDumpFiles.uniqueDump(dir, normalizedBinName)
            ensureInsideDir(canonicalDir, dump)
            dump.writeBytes(classic.toBin())
            var keyFile: File? = null
            if (saveKeys) {
                val keys = classic.keysToBin()
                if (keys != null) {
                    keyFile = MfuDumpFiles.keyFileFor(dump)
                    ensureInsideDir(canonicalDir, keyFile)
                    keyFile.writeBytes(keys)
                }
            }
            return SavedDump(dump, keyFile)
        }
        val dump = MfuDumpFiles.unique(dir, normalizedBinName)
        ensureInsideDir(canonicalDir, dump)
        if (ultralight != null) {
            dump.writeBytes(MfuDumpWriter.toBin(ultralight))
        } else {
            dump.writeBytes(PageDumpWriter.toBin(pages!!))
        }
        return SavedDump(dump, null)
    }

    private fun ensureInsideDir(canonicalDir: File, target: File) {
        if (target.canonicalFile.parentFile != canonicalDir) {
            throw IOException("Refusing to write outside target directory")
        }
    }

    internal fun createExclusiveTarget(
        dir: File,
        canonicalDir: File,
        stem: String,
        extension: String,
        maxCollisions: Int = MAX_COLLISIONS,
        noFreeNameMessage: (String) -> String = { "No free filename for $it" },
    ): File {
        for (suffix in 0..maxCollisions) {
            val candidateName = if (suffix == 0) "$stem$extension" else "$stem-$suffix$extension"
            val candidate = File(dir, candidateName)
            ensureInsideDir(canonicalDir, candidate)
            if (candidate.createNewFile()) return candidate
        }
        throw IOException(noFreeNameMessage("$stem$extension"))
    }
}
