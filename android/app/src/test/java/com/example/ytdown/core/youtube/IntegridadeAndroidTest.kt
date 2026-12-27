package com.example.ytdown.core.youtube

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Vetores do o.C1836Ic do SnapTube: PotResponse com campo desconhecido, PotDescriptor cifrado em
 * AES-GCM e Container em base64 url-safe. O base64 esperado foi gerado fora do Kotlin (Python)
 * com as mesmas constantes: se chave, IV, prefixo, ordem dos campos ou padding mudarem, quebra.
 */
class IntegridadeAndroidTest {

    private val desc = "DESC-TOKEN-TESTE-123".toByteArray()
    private val backup = "BACKUP-TESTE".toByteArray()
    private val visitante = "VISITANTE123"
    private val tokenEsperado =
        "CpYBCoUBAQ4Bbt0BAQEBAQEBAQEBAQHJkIwvzjjgz0cba1uG__eK9F7RsA5ai9iSsOWw85YgzU8LYOVryRAeRG3eDsLOwre7zHRYHUs2RR8d7r8pva8MDhxiDa-PuoTBfPuNDvYJUT7A54BZL5lj3MZcye_ZYc8l3HYVIOUWEx1ujKZjymFirFGaIhIMQkFDS1VQLVRFU1RF"

    // Resposta vazia do getPoIntegrityToken (desc e backup ByteString vazios), gerada fora do Kotlin.
    private val tokenVazioEsperado =
        "CnUKcQEOAW7dAQEBAQEBAQEBAQEByZCML8444M9HG2tbhv_3ivRe0bAOWovYkrDlsPOWIM1PC2Dla8kQHkRt3g7CzsK3u8x0WB1LNkUfHe6_Kb2vDA4cYg2vj7qEwXz7jQ72CUVeY-9U2W_XGaNgPyBahbHhEgA"

    private fun varint(n: Int): ByteArray {
        val saida = ByteArrayOutputStream()
        var v = n
        while (true) {
            if (v and 0x7F.inv() == 0) {
                saida.write(v)
                return saida.toByteArray()
            }
            saida.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
    }

    private fun campoBytes(tag: Int, dados: ByteArray): ByteArray =
        varint((tag shl 3) or 2) + varint(dados.size) + dados

    private fun campoInt(tag: Int, valor: Int): ByteArray = varint(tag shl 3) + varint(valor)

    private fun potResponse(desc: ByteArray?, time: Int?, backup: ByteArray?): ByteArray {
        val saida = ByteArrayOutputStream()
        if (desc != null) saida.write(campoBytes(1, desc))
        if (time != null) saida.write(campoInt(2, time))
        if (backup != null) saida.write(campoBytes(3, backup))
        return saida.toByteArray()
    }

    @Test
    fun `le o PotResponse com campo desconhecido no meio`() {
        val corpo = "0a14444553432d544f4b454e2d54455354452d31323310a0384a0769676e6f7261721a0c4241434b55502d5445535445"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()

        val r = ProtocoloDeIntegridade.lerResposta(corpo)!!

        assertArrayEquals(desc, r.desc)
        assertArrayEquals(backup, r.backup)
        assertEquals(7200, r.segundos)
    }

    @Test
    fun `resposta vazia ou sem campos vira desc e backup vazios`() {
        val vazia = ProtocoloDeIntegridade.lerResposta(ByteArray(0))!!
        assertArrayEquals(ByteArray(0), vazia.desc)
        assertArrayEquals(ByteArray(0), vazia.backup)
        assertNull(vazia.segundos)

        val semDesc = ProtocoloDeIntegridade.lerResposta(potResponse(null, 7200, backup))!!
        assertArrayEquals(ByteArray(0), semDesc.desc)
        assertArrayEquals(backup, semDesc.backup)
        assertEquals(7200, semDesc.segundos)

        val semBackup = ProtocoloDeIntegridade.lerResposta(potResponse(desc, 7200, null))!!
        assertArrayEquals(desc, semBackup.desc)
        assertArrayEquals(ByteArray(0), semBackup.backup)

        val vaziosExplicitos =
            ProtocoloDeIntegridade.lerResposta(potResponse(ByteArray(0), 7200, ByteArray(0)))!!
        assertArrayEquals(ByteArray(0), vaziosExplicitos.desc)
        assertArrayEquals(ByteArray(0), vaziosExplicitos.backup)
    }

    @Test
    fun `resposta truncada ou com tipo desconhecido vira null`() {
        assertNull(ProtocoloDeIntegridade.lerResposta(byteArrayOf(0x0A, 0x05, 1, 2, 3)))
        assertNull(ProtocoloDeIntegridade.lerResposta(byteArrayOf(0x08, 0x80.toByte())))
        assertNull(ProtocoloDeIntegridade.lerResposta(byteArrayOf(0x0B)))
        assertNull(ProtocoloDeIntegridade.lerResposta(byteArrayOf(0x12, 0x7F)))
    }

    @Test
    fun `monta o mesmo token do vetor conhecido`() {
        assertEquals(tokenEsperado, ProtocoloDeIntegridade.montarToken(visitante, desc, backup))
    }

    @Test
    fun `token muda com o visitorData e aceita desc e backup vazios`() {
        assertTrue(ProtocoloDeIntegridade.montarToken("OUTRO", desc, backup) != tokenEsperado)
        try {
            ProtocoloDeIntegridade.montarToken("", desc, backup)
            throw AssertionError("deveria recusar visitorData vazio")
        } catch (e: IllegalArgumentException) {
            assertEquals("visitorData vazio", e.message)
        }
        assertEquals(
            tokenVazioEsperado,
            ProtocoloDeIntegridade.montarToken(visitante, ByteArray(0), ByteArray(0)),
        )
    }

    @Test
    fun `cache vale o time menos 30 min com piso de 5 min`() {
        assertEquals(5_400_000L, CacheDeIntegridade.validadeMs(7200))
        assertEquals(5_400_000L, CacheDeIntegridade.validadeMs(null))
        assertEquals(5_400_000L, CacheDeIntegridade.validadeMs(0))
        assertEquals(5_400_000L, CacheDeIntegridade.validadeMs(-10))
        assertEquals(300_000L, CacheDeIntegridade.validadeMs(600))
        assertEquals(300_000L, CacheDeIntegridade.validadeMs(1800))
        assertEquals(600_000L, CacheDeIntegridade.validadeMs(2400))
    }

    @Test
    fun `cache so devolve para o mesmo visitorData e antes de vencer`() {
        val cache = CacheDeIntegridade()
        cache.guardar("VD1", "TOK", agoraMs = 1_000, segundos = 7200)
        val venceEm = 1_000 + 5_400_000L

        assertEquals("TOK", cache.obter("VD1", 1_000))
        assertEquals("TOK", cache.obter("VD1", venceEm - 1))
        assertNull(cache.obter("VD1", venceEm))
        assertNull(cache.obter("VD2", 1_000))

        cache.invalidar()
        assertNull(cache.obter("VD1", 1_000))
    }

    private class HttpFalso(private val respostas: ArrayDeque<Any>) : HttpIntegridade {
        val pedidos = mutableListOf<Pair<String, ByteArray>>()

        override suspend fun postar(url: String, corpo: ByteArray): ByteArray {
            pedidos += url to corpo
            return when (val r = respostas.removeFirst()) {
                is ByteArray -> r
                is Exception -> throw r
                else -> error("resposta inesperada")
            }
        }
    }

    @Test
    fun `gerador posta o asset, guarda no cache e renova quando vence ou troca o visitorData`() = runTest {
        val corpo = potResponse(desc, 7200, backup)
        val http = HttpFalso(ArrayDeque(listOf(corpo, corpo, corpo)))
        var agora = 0L
        val gerador = GeradorDeIntegridadeAndroid(
            lerAsset = { byteArrayOf(1, 2, 3) },
            http = http,
            relogio = { agora },
        )
        val esperado = ProtocoloDeIntegridade.montarToken("VD1", desc, backup)

        assertEquals(esperado, gerador.obter("VD1"))
        assertEquals(ProtocoloDeIntegridade.URL, http.pedidos[0].first)
        assertArrayEquals(byteArrayOf(1, 2, 3), http.pedidos[0].second)

        // Cache: mesmo visitorData dentro do prazo nao faz outro POST.
        agora = 5_400_000L - 1
        assertEquals(esperado, gerador.obter("VD1"))
        assertEquals(1, http.pedidos.size)

        // Venceu: renova.
        agora = 5_400_000L
        assertEquals(esperado, gerador.obter("VD1"))
        assertEquals(2, http.pedidos.size)

        // VisitorData novo: outro POST, mesmo com o token antigo ainda valido.
        assertEquals(ProtocoloDeIntegridade.montarToken("VD2", desc, backup), gerador.obter("VD2"))
        assertEquals(3, http.pedidos.size)
    }

    @Test
    fun `gerador nao guarda cache em falha e faz pausa de 5 min`() = runTest {
        val http = HttpFalso(ArrayDeque(listOf(IllegalStateException("rede"), potResponse(desc, 7200, backup))))
        var agora = 1_000L
        val gerador = GeradorDeIntegridadeAndroid(
            lerAsset = { byteArrayOf(1) },
            http = http,
            relogio = { agora },
        )

        try {
            gerador.obter("VD1")
            throw AssertionError("deveria propagar a falha")
        } catch (e: IllegalStateException) {
            assertEquals("rede", e.message)
        }
        assertEquals(1, http.pedidos.size)

        // Dentro da pausa: null sem tocar na rede.
        agora += GeradorDeIntegridadeAndroid.PAUSA_APOS_FALHA_MS - 1
        assertNull(gerador.obter("VD1"))
        assertEquals(1, http.pedidos.size)

        // Passada a pausa: tenta de novo e o sucesso sai do cache na chamada seguinte.
        agora += 1
        val token = ProtocoloDeIntegridade.montarToken("VD1", desc, backup)
        assertEquals(token, gerador.obter("VD1"))
        assertEquals(2, http.pedidos.size)
        assertEquals(token, gerador.obter("VD1"))
        assertEquals(2, http.pedidos.size)
    }

    @Test
    fun `gerador aceita resposta vazia e guarda o token no cache`() = runTest {
        val http = HttpFalso(ArrayDeque(listOf(ByteArray(0), ByteArray(0))))
        var agora = 0L
        val gerador = GeradorDeIntegridadeAndroid(
            lerAsset = { byteArrayOf(1) },
            http = http,
            relogio = { agora },
        )
        val esperado = ProtocoloDeIntegridade.montarToken("VD1", ByteArray(0), ByteArray(0))

        assertEquals(esperado, gerador.obter("VD1"))
        assertEquals(1, http.pedidos.size)

        // Sem time: prazo padrao de 7200 s menos 30 min, como o SnapTube.
        agora = 5_400_000L - 1
        assertEquals(esperado, gerador.obter("VD1"))
        assertEquals(1, http.pedidos.size)
        agora = 5_400_000L
        assertEquals(esperado, gerador.obter("VD1"))
        assertEquals(2, http.pedidos.size)
    }

    @Test
    fun `gerador recusa resposta invalida e visitorData vazio`() = runTest {
        val http = HttpFalso(ArrayDeque(listOf(byteArrayOf(0x0B))))
        val gerador = GeradorDeIntegridadeAndroid(lerAsset = { byteArrayOf(1) }, http = http, relogio = { 0L })

        try {
            gerador.obter("VD1")
            throw AssertionError("deveria recusar resposta invalida")
        } catch (e: IllegalStateException) {
            assertEquals("invalid response", e.message)
        }
        try {
            gerador.obter(" ")
            throw AssertionError("deveria recusar visitorData vazio")
        } catch (e: IllegalArgumentException) {
            assertEquals("visitorData vazio", e.message)
        }
    }
}
