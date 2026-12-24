package com.example.ytdown.core.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * O integrity token vence no prazo que o GenerateIT devolve; o token GVS vale pela sessao (amarrado
 * ao visitorData); o de player e por video. Tudo cai junto quando a sessao vence.
 */
class ValidadeDoPoTokenTest {

    private val hora = 3_600L

    @Test
    fun `renova dez minutos antes do prazo do YouTube`() {
        val v = ValidadeDoPoToken()
        v.iniciarSessao("VD", "GVS", agoraMs = 0, segundosDoYouTube = 12 * hora)

        assertTrue(v.sessaoValida(agoraMs = 12 * hora * 1000 - 10 * 60 * 1000 - 1))
        assertFalse(v.sessaoValida(agoraMs = 12 * hora * 1000 - 10 * 60 * 1000))
    }

    @Test
    fun `prazo curto nao vira negativo, usa metade dele`() {
        val v = ValidadeDoPoToken()
        v.iniciarSessao("VD", "GVS", agoraMs = 1_000, segundosDoYouTube = 300)

        assertTrue(v.sessaoValida(agoraMs = 1_000 + 150_000 - 1))
        assertFalse(v.sessaoValida(agoraMs = 1_000 + 150_000))
    }

    @Test
    fun `prazo ausente ou invalido usa o padrao`() {
        val v = ValidadeDoPoToken()
        v.iniciarSessao("VD", "GVS", agoraMs = 0, segundosDoYouTube = null)

        assertEquals(ValidadeDoPoToken.venceEm(0, ValidadeDoPoToken.PRAZO_PADRAO_S), ValidadeDoPoToken.venceEm(0, null))
        assertEquals(ValidadeDoPoToken.venceEm(0, ValidadeDoPoToken.PRAZO_PADRAO_S), ValidadeDoPoToken.venceEm(0, -5))
        assertTrue(v.sessaoValida(agoraMs = 60_000))
    }

    @Test
    fun `sem sessao nao ha credencial`() {
        val v = ValidadeDoPoToken()
        assertFalse(v.sessaoValida(0))
        assertNull(v.credencial("dQw4w9WgXcQ", 0))
        assertNull(v.emCache("dQw4w9WgXcQ", 0))
    }

    @Test
    fun `credencial usa o token de player do video certo`() {
        val v = ValidadeDoPoToken()
        v.iniciarSessao("VD", "GVS", agoraMs = 0, segundosDoYouTube = hora)
        v.guardarPlayer("aaaaaaaaaaa", "PA")

        assertEquals(CredencialDoYouTube("VD", "GVS", "PA"), v.emCache("aaaaaaaaaaa", 0))
        // Outro video: ainda nao cunhado, nao esta em cache, mas a sessao serve sem token de player.
        assertNull(v.emCache("bbbbbbbbbbb", 0))
        assertEquals(CredencialDoYouTube("VD", "GVS", null), v.credencial("bbbbbbbbbbb", 0))
    }

    @Test
    fun `sessao vencida derruba tudo e nova sessao comeca limpa`() {
        val v = ValidadeDoPoToken()
        v.iniciarSessao("VD", "GVS", agoraMs = 0, segundosDoYouTube = hora)
        v.guardarPlayer("aaaaaaaaaaa", "PA")
        val depois = hora * 1000

        assertNull(v.emCache("aaaaaaaaaaa", depois))
        assertNull(v.credencial("aaaaaaaaaaa", depois))

        v.iniciarSessao("VD2", "GVS2", agoraMs = depois, segundosDoYouTube = hora)
        assertEquals(CredencialDoYouTube("VD2", "GVS2", null), v.credencial("aaaaaaaaaaa", depois))
    }

    @Test
    fun `invalidar descarta a sessao`() {
        val v = ValidadeDoPoToken()
        v.iniciarSessao("VD", "GVS", agoraMs = 0, segundosDoYouTube = hora)
        v.invalidar()
        assertFalse(v.sessaoValida(0))
    }

    @Test
    fun `guarda no maximo os tokens de player mais recentes`() {
        val v = ValidadeDoPoToken(maxPlayers = 2)
        v.iniciarSessao("VD", "GVS", agoraMs = 0, segundosDoYouTube = hora)
        v.guardarPlayer("aaaaaaaaaaa", "PA")
        v.guardarPlayer("bbbbbbbbbbb", "PB")
        v.emCache("aaaaaaaaaaa", 0) // usado: fica
        v.guardarPlayer("ccccccccccc", "PC")

        assertEquals("PA", v.emCache("aaaaaaaaaaa", 0)?.poTokenPlayer)
        assertNull(v.emCache("bbbbbbbbbbb", 0))
        assertEquals("PC", v.emCache("ccccccccccc", 0)?.poTokenPlayer)
    }

    @Test
    fun `depois de uma falha espera antes de tentar de novo`() {
        val v = ValidadeDoPoToken()
        assertTrue(v.podeTentar(agoraMs = 0))

        v.registrarFalha(agoraMs = 1_000)
        assertFalse(v.podeTentar(agoraMs = 1_000 + ValidadeDoPoToken.PAUSA_APOS_FALHA_MS - 1))
        assertTrue(v.podeTentar(agoraMs = 1_000 + ValidadeDoPoToken.PAUSA_APOS_FALHA_MS))
    }

    @Test
    fun `sessao nova apaga a falha`() {
        val v = ValidadeDoPoToken()
        v.registrarFalha(agoraMs = 0)
        v.iniciarSessao("VD", "GVS", agoraMs = 1, segundosDoYouTube = hora)

        assertTrue(v.podeTentar(agoraMs = 2))
    }
}
