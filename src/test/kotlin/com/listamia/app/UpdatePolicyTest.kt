package com.listamia.app

import com.listamia.app.update.*
import java.net.URI
import java.security.MessageDigest
import kotlin.test.*

class UpdatePolicyTest {
    private val hash = "ab".repeat(32)
    private fun release(tag: String = "v0.1.0", code: String = "0.1.6",
                        draft: Boolean = false, prerelease: Boolean = false,
                        digest: String = "sha256:" + hash,
                        size: Long = 80_000_000,
                        url: String = "https://github.com/" + ReleasePolicy.REPOSITORY + "/releases/download/" + tag + "/Listamia.exe") =
        """
        {"tag_name":"$tag","draft":$draft,"prerelease":$prerelease,
         "body":"New release\n<!-- Listamia-Windows-InstallerVersion: $code -->",
         "assets":[{"name":"Listamia.exe","state":"uploaded","size":$size,
           "digest":"$digest","browser_download_url":"$url"}]}
        """.trimIndent()

    @Test fun stableIsNewerThanSameVersionRc() {
        val found = assertNotNull(ReleasePolicy.parse(release()))
        assertEquals("0.1.0",found.version)
        assertEquals("0.1.6",found.installer)
        assertEquals(hash,found.sha256)
        assertEquals("New release",found.notes)
        assertNull(ReleasePolicy.parse(release(),current="0.1.0"))
    }
    @Test fun ignoresDraftsAndPrereleasesAndDowngrades() {
        assertNull(ReleasePolicy.parse(release(draft=true)))
        assertNull(ReleasePolicy.parse(release(prerelease=true)))
        assertNull(ReleasePolicy.parse(release(tag="v0.1.0-rc4")))
        assertNull(ReleasePolicy.parse(release(tag="v0.0.9")))
    }
    @Test fun rejectsInstallerVersionRollback() {
        assertFails { ReleasePolicy.parse(release(code="0.1.5")) }
        assertFails { ReleasePolicy.parse(release(code="0.1.4")) }
        assertFails { ReleasePolicy.parse(release(code="0.1.3")) }
        assertFails { ReleasePolicy.parse(release(code="0.1.2")) }
        assertFails { ReleasePolicy.parse(release(code="0.256.4")) }
    }
    @Test fun rejectsMissingDigestAndWrongHostAndOversize() {
        assertFails { ReleasePolicy.parse(release(digest="null")) }
        assertFails { ReleasePolicy.parse(release(url="https://example.com/Listamia.exe")) }
        assertFails { ReleasePolicy.parse(release(size=ReleasePolicy.MAX_BYTES + 1)) }
        assertFails { ReleasePolicy.parse(release().replace("Listamia.exe","Wrong.exe")) }
    }
    @Test fun redirectPolicyAndNumericComparison() {
        assertTrue(ReleasePolicy.allowed(URI.create("https://release-assets.githubusercontent.com/file"),false))
        assertFalse(ReleasePolicy.allowed(URI.create("http://github.com/file"),false))
        assertFalse(ReleasePolicy.allowed(URI.create("https://github.com.evil.example/file"),false))
        assertFalse(ReleasePolicy.allowed(URI.create("https://github.com@evil.example/file"),false))
        assertFalse(ReleasePolicy.allowed(URI.create("https://github.com/file"),true))
        assertTrue(Version.parse("0.10.0")!! > Version.parse("0.9.9")!!)
        assertTrue(Version.parse("0.1.0")!! > Version.parse("0.1.0-rc99")!!)
    }
    @Test fun sha256Encoding() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            WindowsUpdater.hex(MessageDigest.getInstance("SHA-256").digest("abc".toByteArray())))
    }
}
