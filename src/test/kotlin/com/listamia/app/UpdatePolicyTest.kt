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

    private fun fromRc5(body: String, current: String = "0.1.0-rc5") =
        ReleasePolicy.parse(body, current, "0.1.5")

    @Test fun stable020IsOfferedToRc5Only() {
        val metadata = release(tag = "v0.2.0", code = "0.2.0")
        assertEquals("0.2.0", assertNotNull(fromRc5(metadata)).version)
        assertNull(ReleasePolicy.parse(metadata))
    }

    @Test fun stable021IsOfferedTo020() {
        val metadata = release(tag = "v0.2.1", code = "0.2.1")
        assertEquals("0.2.1", assertNotNull(ReleasePolicy.parse(metadata,"0.2.0","0.2.0")).version)
        assertNull(ReleasePolicy.parse(metadata))
    }

    @Test fun stable022IsOfferedTo021() {
        val metadata = release(tag = "v0.2.2", code = "0.2.2")
        assertEquals("0.2.2", assertNotNull(ReleasePolicy.parse(metadata,"0.2.1","0.2.1")).version)
        assertNull(ReleasePolicy.parse(metadata))
    }

    @Test fun stableIsNewerThanSameVersionRc() {
        val found = assertNotNull(fromRc5(release()))
        assertEquals("0.1.0",found.version)
        assertEquals("0.1.6",found.installer)
        assertEquals(hash,found.sha256)
        assertEquals("New release",found.notes)
        assertNull(fromRc5(release(),current="0.1.0"))
    }
    @Test fun ignoresDraftsAndPrereleasesAndDowngrades() {
        assertNull(fromRc5(release(draft=true)))
        assertNull(fromRc5(release(prerelease=true)))
        assertNull(fromRc5(release(tag="v0.1.0-rc4")))
        assertNull(fromRc5(release(tag="v0.0.9")))
    }
    @Test fun rejectsInstallerVersionRollback() {
        assertFails { fromRc5(release(code="0.1.5")) }
        assertFails { fromRc5(release(code="0.1.4")) }
        assertFails { fromRc5(release(code="0.1.3")) }
        assertFails { fromRc5(release(code="0.1.2")) }
        assertFails { fromRc5(release(code="0.256.4")) }
    }
    @Test fun rejectsMissingDigestAndWrongHostAndOversize() {
        assertFails { fromRc5(release(digest="null")) }
        assertFails { fromRc5(release(url="https://example.com/Listamia.exe")) }
        assertFails { fromRc5(release(size=ReleasePolicy.MAX_BYTES + 1)) }
        assertFails { fromRc5(release().replace("Listamia.exe","Wrong.exe")) }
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
