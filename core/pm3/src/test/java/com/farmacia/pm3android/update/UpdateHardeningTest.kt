// Unit tests for updater redirect allowlist, JSON size cap, and multi-signer verification.
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

class UpdateHardeningTest {

    @Test
    fun urlAllowlistAcceptsOnlyHttpsGitHubAndCdn() {
        assertTrue(UpdateManager.isAllowedUrl(URL("https://api.github.com/repos/M35mar/RFIDtools/releases/latest")))
        assertTrue(UpdateManager.isAllowedUrl(URL("https://github.com/M35mar/RFIDtools/releases/download/v2.5.0/app.apk")))
        assertTrue(UpdateManager.isAllowedUrl(URL("https://objects.githubusercontent.com/github-production-release-asset/123")))
        assertTrue(UpdateManager.isAllowedUrl(URL("https://release-assets.githubusercontent.com/file.apk")))

        assertFalse(UpdateManager.isAllowedUrl(URL("http://github.com/M35mar/RFIDtools")))
        assertFalse(UpdateManager.isAllowedUrl(URL("https://evil.example.com/app.apk")))
        assertFalse(UpdateManager.isAllowedUrl(URL("https://github.com.evil.example.com/app.apk")))
        assertFalse(UpdateManager.isAllowedUrl(URL("https://githubusercontent.com/file.apk")))
        assertFalse(UpdateManager.isAllowedUrl(URL("https://user:pass@github.com/file.apk")))
    }

    @Test
    fun resolveRedirectValidatesSchemeAndHost() {
        val origin = URL("https://github.com/M35mar/RFIDtools/releases/download/v2.5.0/app.apk")
        val cdn = UpdateManager.resolveRedirect(
            origin,
            "https://objects.githubusercontent.com/asset/12345",
        )
        assertEquals("objects.githubusercontent.com", cdn.host)

        val relative = UpdateManager.resolveRedirect(origin, "/M35mar/RFIDtools/releases/latest")
        assertEquals("https://github.com/M35mar/RFIDtools/releases/latest", relative.toString())

        try {
            UpdateManager.resolveRedirect(origin, "http://objects.githubusercontent.com/asset/12345")
            fail("Expected HTTP downgrade redirect to be rejected")
        } catch (_: UpdateManager.UntrustedRedirectException) {
            // expected
        }

        try {
            UpdateManager.resolveRedirect(origin, "https://attacker.invalid/app.apk")
            fail("Expected foreign host redirect to be rejected")
        } catch (_: UpdateManager.UntrustedRedirectException) {
            // expected
        }
    }

    @Test
    fun openFollowingRedirectsFollowsAllowedHopsAndEnforcesLimit() {
        val hops = mutableListOf<FakeHttpConnection>()
        val responses = mapOf(
            "https://github.com/hop0" to Pair(302, "https://github.com/hop1"),
            "https://github.com/hop1" to Pair(307, "https://objects.githubusercontent.com/final"),
            "https://objects.githubusercontent.com/final" to Pair(200, null),
        )
        val manager = newManager { url ->
            val (code, loc) = responses.getValue(url.toString())
            FakeHttpConnection(url, code, loc).also { hops += it }
        }

        val finalConn = manager.openFollowingRedirects("https://github.com/hop0")
        assertEquals(200, finalConn.responseCode)
        assertEquals("https://objects.githubusercontent.com/final", finalConn.url.toString())
        assertEquals(3, hops.size)
        assertTrue(hops[0].disconnected)
        assertTrue(hops[1].disconnected)
        assertFalse(hops[2].disconnected)
        assertTrue(hops.all { !it.instanceFollowRedirects })
    }

    @Test
    fun openFollowingRedirectsRejectsExcessiveHops() {
        val manager = newManager { url ->
            val index = url.path.removePrefix("/hop").toInt()
            FakeHttpConnection(url, 302, "https://github.com/hop${index + 1}")
        }
        try {
            manager.openFollowingRedirects("https://github.com/hop0")
            fail("Expected too many redirects to throw IOException")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("redirect"))
        }
    }

    @Test
    fun openFollowingRedirectsRejectsUntrustedTarget() {
        val manager = newManager { url ->
            FakeHttpConnection(url, 302, "https://evil.example.com/payload.apk")
        }
        try {
            manager.openFollowingRedirects("https://github.com/start")
            fail("Expected untrusted redirect to throw IOException")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("untrusted"))
        }
    }

    @Test
    fun readTextLimitedCapsResponseSize() {
        val ok = ByteArrayInputStream("hello".toByteArray())
        assertEquals("hello", UpdateManager.readTextLimited(ok, 5))

        val oversized = ByteArrayInputStream(ByteArray(1025) { 'a'.code.toByte() })
        try {
            UpdateManager.readTextLimited(oversized, 1024)
            fail("Expected ResponseTooLargeException")
        } catch (_: UpdateManager.ResponseTooLargeException) {
            // expected
        }
    }

    @Test
    fun apkInstallerComparesFullSignerSet() {
        val certA = byteArrayOf(0x01, 0x02, 0x03)
        val certB = byteArrayOf(0x04, 0x05, 0x06)
        val certC = byteArrayOf(0x07, 0x08, 0x09)

        val setAB = ApkInstaller.digestSigners(listOf(certA, certB))
        val setBA = ApkInstaller.digestSigners(listOf(certB, certA))
        val setA = ApkInstaller.digestSigners(listOf(certA))
        val setAC = ApkInstaller.digestSigners(listOf(certA, certC))

        assertNotNull(setAB)
        assertEquals(2, setAB!!.size)
        assertNull(ApkInstaller.digestSigners(emptyList()))

        assertTrue(ApkInstaller.signersMatch(setAB, setBA))
        assertFalse(ApkInstaller.signersMatch(setAB, setA))
        assertFalse(ApkInstaller.signersMatch(setAB, setAC))
        assertFalse(ApkInstaller.signersMatch(null, setA))
        assertFalse(ApkInstaller.signersMatch(emptySet(), emptySet()))
    }

    private fun newManager(factory: (URL) -> HttpURLConnection): UpdateManager =
        UpdateManager(
            context = null,
            connectionFactory = factory,
            stringProvider = { id, _ ->
                when (id) {
                    com.farmacia.pm3android.R.string.update_err_too_many_redirects -> "too many redirects"
                    com.farmacia.pm3android.R.string.update_err_untrusted_redirect -> "untrusted redirect"
                    else -> "err-$id"
                }
            },
        )

    private class FakeHttpConnection(
        url: URL,
        private val status: Int,
        private val location: String? = null,
    ) : HttpURLConnection(url) {
        var disconnected = false

        override fun getResponseCode(): Int = status
        override fun getHeaderField(name: String?): String? =
            if (name.equals("Location", ignoreCase = true)) location else null
        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun disconnect() {
            disconnected = true
        }
        override fun usingProxy(): Boolean = false
        override fun connect() = Unit
    }
}
