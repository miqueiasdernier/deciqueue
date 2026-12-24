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

    @Test fun `an address said aloud`() {
        assertEquals("https://relay.example.com", SpokenText.address("HTTPS, dois pontos, barra, barra, relay ponto example ponto com."))
        assertEquals("https://meu-relay.example.com/v1", SpokenText.address("https dois pontos barra barra meu hífen relay ponto example ponto com barra v1"))
        assertEquals("https://relay.example.com", SpokenText.address("https://relay.example.com"))
        assertEquals("pontoalto.example.com", SpokenText.address("pontoalto ponto example ponto com"))
    }
}
