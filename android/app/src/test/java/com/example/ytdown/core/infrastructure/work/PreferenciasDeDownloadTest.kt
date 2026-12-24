package com.example.ytdown.core.infrastructure.work

import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * As mesmas opcoes do SnapTube (lidas no codigo dele em 24/12/2026): musicas ao mesmo tempo no
 * Wi-Fi e nos dados moveis, de 1 a 10, padrao 2; e o download em 4 conexoes, ligado por padrao.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class PreferenciasDeDownloadTest {

    private fun preferencias() = PreferenciasDeDownload(RuntimeEnvironment.getApplication())

    @Test
    fun `padrao igual ao do SnapTube`() {
        val p = preferencias()
        assertEquals(2, p.simultaneos(emWifi = true))
        assertEquals(2, p.simultaneos(emWifi = false))
        assertTrue(p.variasConexoes)
        assertEquals(4, p.conexoes)
    }

    @Test
    fun `wifi e dados moveis sao separados`() {
        val p = preferencias()
        p.definirSimultaneos(emWifi = true, quantos = 10)
        p.definirSimultaneos(emWifi = false, quantos = 1)

        assertEquals(10, preferencias().simultaneos(emWifi = true))
        assertEquals(1, preferencias().simultaneos(emWifi = false))
    }

    @Test
    fun `fica entre 1 e 10`() {
        val p = preferencias()
        p.definirSimultaneos(emWifi = true, quantos = 50)
        p.definirSimultaneos(emWifi = false, quantos = 0)

        assertEquals(10, p.simultaneos(emWifi = true))
        assertEquals(1, p.simultaneos(emWifi = false))
    }

    @Test
    fun `desligar varias conexoes baixa em uma`() {
        val p = preferencias()
        p.variasConexoes = false

        assertEquals(1, preferencias().conexoes)
    }
}
