// Bounded stream copy helper shared across file, key and script imports.
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.data

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

object StreamCopy {

    const val MAX_KEY_OR_SCRIPT_BYTES: Long = 2L * 1024 * 1024
    const val MAX_IMPORT_BYTES: Long = 64L * 1024 * 1024
    private const val BUFFER_BYTES = 64 * 1024

    class SizeLimitExceededException(val maxBytes: Long) :
        IOException("File exceeds ${maxBytes / (1024 * 1024)} MB limit")

    /**
     * Copies [source] into [sink] up to [maxBytes]. Throws [onLimitExceeded]
     * as soon as the stream exceeds the cap so an oversized SAF document cannot
     * exhaust internal storage.
     */
    fun copyLimited(
        source: InputStream,
        sink: OutputStream,
        maxBytes: Long,
        onLimitExceeded: () -> Throwable = { SizeLimitExceededException(maxBytes) },
    ): Long {
        val buffer = ByteArray(BUFFER_BYTES)
        var total = 0L
        while (true) {
            val read = source.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw onLimitExceeded()
            }
            sink.write(buffer, 0, read)
        }
        return total
    }
}
