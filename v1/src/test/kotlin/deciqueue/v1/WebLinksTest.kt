package deciqueue.v1

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WebLinksTest {
    @Test
    fun absoluteWebUrlsOpen() {
        assertEquals("https://openpoet.example.com/app/artifact/2331b3c7", WebLinks.openable(" https://openpoet.example.com/app/artifact/2331b3c7 "))
        assertEquals("http://docs.example.org/a?b=1#c", WebLinks.openable("http://docs.example.org/a?b=1#c"))
    }

    @Test
    fun whatABrowserCannotOpenIsRefused() {
        // D-393 reached the app with an empty url: the button opened nothing.
        for (bad in listOf(null, "", "  ", "/app/artifact/2331b3c7", "app/x", "javascript:alert(1)", "ftp://example.org/x", "https:///nohost", "ht tp://x")) {
            assertNull(WebLinks.openable(bad), "accepted $bad")
        }
    }
}
