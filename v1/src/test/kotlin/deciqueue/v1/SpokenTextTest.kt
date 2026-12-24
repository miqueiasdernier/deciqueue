package deciqueue.v1

import kotlin.test.Test
import kotlin.test.assertEquals

class SpokenTextTest {
    @Test fun `goes after what is written, never over it`() {
        assertEquals("pode seguir", SpokenText.append("", " pode seguir \n"))
        assertEquals("Sim, mas pode seguir", SpokenText.append("Sim, mas", "pode seguir"))
        assertEquals("Sim, mas pode seguir", SpokenText.append("Sim, mas ", "pode seguir"))
        assertEquals("linha\npode seguir", SpokenText.append("linha\n", "pode seguir"))
        assertEquals("Sim", SpokenText.append("Sim", "  "))
    }
}
