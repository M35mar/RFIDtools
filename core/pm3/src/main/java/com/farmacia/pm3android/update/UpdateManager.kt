// GitHub release check and APK download. No third-party HTTP library: the
// updater only needs two GET requests, so HttpURLConnection keeps the APK
// small and the dependency list short.
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.update

import android.content.Context
import com.farmacia.pm3android.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

class UpdateManager internal constructor(
    private val context: Context?,
    private val connectionFactory: (URL) -> HttpURLConnection = {
        it.openConnection() as HttpURLConnection
    },
    private val stringProvider: (Int, Array<out Any>) -> String = { id, args ->
        val ctx = requireNotNull(context)
        if (args.isEmpty()) ctx.getString(id) else ctx.getString(id, *args)
    },
) {

    constructor(context: Context) : this(
        context = context,
        connectionFactory = { it.openConnection() as HttpURLConnection },
    )

    companion object {
        private const val OWNER = "M35mar"
        private const val REPO = "RFIDtools"
        private const val API_URL = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"
        private const val USER_AGENT = "RFIDtools-Android"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val MAX_APK_BYTES = 256L * 1024 * 1024
        internal const val MAX_JSON_BYTES = 1024 * 1024
        private const val MAX_ERROR_BODY_BYTES = 4 * 1024
        internal const val MAX_REDIRECTS = 5
        private const val PROGRESS_INTERVAL_MS = 80L

        private val EXACT_ALLOWED_HOSTS = setOf("api.github.com", "github.com")
        private const val ALLOWED_HOST_SUFFIX = ".githubusercontent.com"

        internal fun isAllowedUrl(url: URL): Boolean {
            if (!url.protocol.equals("https", ignoreCase = true)) return false
            if (!url.userInfo.isNullOrEmpty()) return false
            val host = url.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
            if (host.isEmpty()) return false
            if (host in EXACT_ALLOWED_HOSTS) return true
            return host.endsWith(ALLOWED_HOST_SUFFIX) &&
                host.length > ALLOWED_HOST_SUFFIX.length
        }

        internal fun isRedirectStatus(code: Int): Boolean =
            code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 ||
                code == 308

        internal fun resolveRedirect(current: URL, location: String): URL {
            val next = URL(current, location.trim())
            if (!isAllowedUrl(next)) {
                throw UntrustedRedirectException(next.toString())
            }
            return next
        }

        internal fun readTextLimited(input: InputStream, maxBytes: Int): String {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > maxBytes) {
                    throw ResponseTooLargeException(maxBytes)
                }
                out.write(buffer, 0, count)
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }

    internal class UntrustedRedirectException(val url: String) : IOException("Untrusted redirect: $url")
    internal class ResponseTooLargeException(val maxBytes: Int) : IOException("Response exceeds $maxBytes bytes")

    private fun msg(resId: Int, vararg args: Any): String = stringProvider(resId, args)

    suspend fun check(currentVersion: String, applicationId: String): ReleaseCheck =
        withContext(Dispatchers.IO) {
            val activeConnection = AtomicReference<HttpURLConnection?>(null)
            coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) activeConnection.get()?.disconnect()
            }
            val connection = openFollowingRedirects(
                initialUrl = API_URL,
                onActive = { activeConnection.set(it) },
            ) {
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            }
            try {
                val code = connection.responseCode
                if (code == HttpURLConnection.HTTP_FORBIDDEN ||
                    code == 429
                ) {
                    throw IOException(rateLimitMessage(connection))
                }
                if (code != HttpURLConnection.HTTP_OK) {
                    throw IOException(serverMessage(connection, code))
                }
                val body = try {
                    connection.inputStream.use { readTextLimited(it, MAX_JSON_BYTES) }
                } catch (_: ResponseTooLargeException) {
                    throw IOException(msg(R.string.update_err_response_too_large))
                }
                val release = UpdateParser.parseRelease(body, applicationId)
                when {
                    release.asset == null -> ReleaseCheck.Incompatible(release)
                    UpdateParser.isNewer(release.versionName, currentVersion) ->
                        ReleaseCheck.Newer(release)
                    else -> ReleaseCheck.Current(release.versionName)
                }
            } finally {
                connection.disconnect()
            }
        }

    suspend fun download(
        asset: ReleaseAsset,
        onProgress: (read: Long, total: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val directory = File(requireNotNull(context).cacheDir, "updates").apply { mkdirs() }
        // Old downloads (including a previous version) are useless: drop them
        // so a failed attempt never leaves an installable stale APK behind.
        directory.listFiles()
            ?.filter { it.name != asset.name }
            ?.forEach { it.delete() }
        val target = File(directory, asset.name)
        if (target.exists() && !target.delete()) {
            throw IOException(msg(R.string.update_err_replace_file, target.name))
        }

        // The digest is mandatory: fail before opening any network socket.
        val expected = asset.sha256
            ?: throw IOException(msg(R.string.update_err_no_sha256))

        // A blocking read holds the socket for up to READ_TIMEOUT_MS; close it
        // as soon as the coroutine is cancelled instead of waiting it out.
        val activeConnection = AtomicReference<HttpURLConnection?>(null)
        coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) activeConnection.get()?.disconnect()
        }
        val connection = openFollowingRedirects(
            initialUrl = asset.downloadUrl,
            onActive = { activeConnection.set(it) },
        ) {
            setRequestProperty("Accept", "application/octet-stream")
        }
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw IOException(serverMessage(connection, code))
            }
            if (!isAllowedUrl(connection.url)) {
                throw IOException(msg(R.string.update_err_untrusted_redirect))
            }
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: asset.sizeBytes
            val maxBytes = if (asset.sizeBytes > 0) {
                minOf(asset.sizeBytes, MAX_APK_BYTES)
            } else {
                MAX_APK_BYTES
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var read = 0L
            var lastReportMs = 0L
            connection.inputStream.use { input ->
                target.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        read += count
                        if (read > maxBytes) {
                            throw IOException(msg(R.string.update_err_apk_too_large))
                        }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        val now = System.currentTimeMillis()
                        if (now - lastReportMs >= PROGRESS_INTERVAL_MS ||
                            (total > 0 && read >= total)
                        ) {
                            lastReportMs = now
                            onProgress(read, total)
                        }
                    }
                }
            }
            if (read == 0L) throw IOException(msg(R.string.update_err_empty_download))
            if (asset.sizeBytes > 0 && read != asset.sizeBytes) {
                throw IOException(msg(R.string.update_err_size_mismatch, asset.sizeBytes, read))
            }
            val actual = digest.digest().joinToString("") {
                "%02x".format(Locale.ROOT, it.toInt() and 0xFF)
            }
            if (!actual.equals(expected, ignoreCase = true)) {
                throw IOException(msg(R.string.update_err_checksum_mismatch))
            }
            target
        } catch (t: Throwable) {
            target.delete()
            throw t
        } finally {
            connection.disconnect()
        }
    }

    internal fun openFollowingRedirects(
        initialUrl: String,
        onActive: (HttpURLConnection) -> Unit = {},
        configure: HttpURLConnection.() -> Unit = {},
    ): HttpURLConnection {
        var current = URL(initialUrl)
        if (!isAllowedUrl(current)) {
            throw IOException(msg(R.string.update_err_untrusted_redirect))
        }
        for (hop in 0..MAX_REDIRECTS) {
            val connection = connectionFactory(current).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", USER_AGENT)
                configure()
            }
            onActive(connection)
            val code = try {
                connection.responseCode
            } catch (t: Throwable) {
                connection.disconnect()
                throw t
            }
            if (!isRedirectStatus(code)) {
                return connection
            }
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            if (location.isNullOrBlank()) {
                throw IOException(msg(R.string.update_err_untrusted_redirect))
            }
            if (hop == MAX_REDIRECTS) {
                throw IOException(msg(R.string.update_err_too_many_redirects))
            }
            current = try {
                resolveRedirect(current, location)
            } catch (_: UntrustedRedirectException) {
                throw IOException(msg(R.string.update_err_untrusted_redirect))
            }
        }
        throw IOException(msg(R.string.update_err_too_many_redirects))
    }

    /** GitHub answers 403/429 when the anonymous rate limit is exhausted. */
    private fun rateLimitMessage(connection: HttpURLConnection): String {
        val reset = connection.getHeaderField("X-RateLimit-Reset")?.toLongOrNull()
        val minutes = reset?.let {
            val seconds = it - System.currentTimeMillis() / 1000
            if (seconds > 0) (seconds / 60) + 1 else 0
        }
        return if (minutes != null && minutes > 0) {
            msg(R.string.update_err_rate_limit_minutes, minutes)
        } else {
            msg(R.string.update_err_rate_limit)
        }
    }

    private fun serverMessage(connection: HttpURLConnection, code: Int): String {
        val body = runCatching {
            (connection.errorStream ?: connection.inputStream)
                ?.use { readTextLimited(it, MAX_ERROR_BODY_BYTES) }
                ?.take(300)
        }.getOrNull().orEmpty()
        val detail = body.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
        return "HTTP $code$detail"
    }
}
