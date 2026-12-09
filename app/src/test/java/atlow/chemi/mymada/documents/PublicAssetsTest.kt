package atlow.chemi.mymada.documents

import org.junit.Assert.assertEquals
import org.junit.Test

class PublicAssetsTest {
    @Test fun usesHttpsOverrideAndFallsBackForInvalidOrigins() {
        assertEquals("https://cdn.example.com/privacy-en.html",
            publicAssetUrl("privacy-en.html", "https://cdn.example.com/"))
        assertEquals("https://cdn.example.com/bls%5B1%5D.pdf",
            publicAssetUrl("bls[1].pdf", "https://cdn.example.com"))
        for (invalid in listOf("", "invalid", "http://example.com", "https://user@example.com",
            "https://example.com/path", "https://example.com?token=x", "https://example.com#fragment",
            "https://example.com:8080", "https:///missing-host")) {
            assertEquals("https://assets.mymada.atlow.dev/privacy.html",
                publicAssetUrl("privacy.html", invalid))
        }
    }
}
