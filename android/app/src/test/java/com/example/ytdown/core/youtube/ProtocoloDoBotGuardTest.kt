package com.example.ytdown.core.youtube

import com.google.gson.JsonParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

/**
 * As mensagens trocadas com https://www.youtube.com/api/jnn/v1/{Create,GenerateIT} e youtubei/v1/visitor_id,
 * no formato descrito pelo LuanRT/BgUtils e pela wiki "PO Token Guide" do yt-dlp.
 */
class ProtocoloDoBotGuardTest {

    // [messageId, [<wrapper>, script], [<wrapper>, url], interpreterHash, program, globalName, null, blob]
    private val desafio =
        """["msg-1",[null,"var vm=1;"],[null,"//www.google.com/js/th/abc.js"],"hash-1","PROGRAMA","trayride",null,"blob-1"]"""

    @Test
    fun `create pede pela requestKey do youtube`() {
        assertEquals(listOf(ProtocoloDoBotGuard.REQUEST_KEY), JsonParser.parseString(ProtocoloDoBotGuard.CORPO_DO_CREATE).asJsonArray.map { it.asString })
    }

    @Test
    fun `desafio sem embaralhar vem no indice zero`() {
        val d = ProtocoloDoBotGuard.lerDesafio("[$desafio]")!!

        assertEquals("msg-1", d.messageId)
        assertEquals("var vm=1;", d.script)
        assertEquals("//www.google.com/js/th/abc.js", d.scriptUrl)
        assertEquals("hash-1", d.interpreterHash)
        assertEquals("PROGRAMA", d.program)
        assertEquals("trayride", d.globalName)
        assertEquals("blob-1", d.clientExperimentsStateBlob)
    }

    @Test
    fun `desafio embaralhado e base64 com cada byte menos 97`() {
        val embaralhado = Base64.getEncoder().encodeToString(desafio.toByteArray().map { (it - 97).toByte() }.toByteArray())
        val d = ProtocoloDoBotGuard.lerDesafio("""[null,"$embaralhado"]""")!!

        assertEquals("PROGRAMA", d.program)
        assertEquals("var vm=1;", d.script)
    }

    @Test
    fun `desafio ilegivel devolve null`() {
        assertNull(ProtocoloDoBotGuard.lerDesafio("<html>erro</html>"))
        assertNull(ProtocoloDoBotGuard.lerDesafio("[]"))
        assertNull(ProtocoloDoBotGuard.lerDesafio("""[["msg"]]"""))
    }

    @Test
    fun `dados para o javascript levam o script baixado quando nao veio embutido`() {
        val d = ProtocoloDoBotGuard.lerDesafio("""[["m",[],[],"h","P","g",null,"b"]]""")!!
        val js = JsonParser.parseString(d.paraJs(scriptBaixado = "var baixado;")).asJsonObject

        assertEquals("var baixado;", js["interpreterJavascript"].asJsonObject["privateDoNotAccessOrElseSafeScriptWrappedValue"].asString)
        assertEquals("P", js["program"].asString)
        assertEquals("g", js["globalName"].asString)
    }

    @Test
    fun `generateIt leva a resposta do botguard escapada`() {
        val corpo = JsonParser.parseString(ProtocoloDoBotGuard.corpoDoGenerateIt("resp\"onse")).asJsonArray

        assertEquals(ProtocoloDoBotGuard.REQUEST_KEY, corpo[0].asString)
        assertEquals("resp\"onse", corpo[1].asString)
    }

    @Test
    fun `integrity token base64 web-safe e prazo em segundos`() {
        val bytes = byteArrayOf(0, 1, -1, 62, 63, -2)
        val websafe = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val it = ProtocoloDoBotGuard.lerIntegrityToken("""["$websafe",43200,21600,"x"]""")!!

        assertArrayEquals(bytes, it.bytes)
        assertEquals(43200L, it.segundos)
    }

    @Test
    fun `integrity token aceita ponto como padding e prazo ausente`() {
        val padrao = Base64.getUrlEncoder().encodeToString(byteArrayOf(1, 2)).replace('=', '.')
        val it = ProtocoloDoBotGuard.lerIntegrityToken("""["$padrao"]""")!!

        assertArrayEquals(byteArrayOf(1, 2), it.bytes)
        assertNull(it.segundos)
        assertNull(ProtocoloDoBotGuard.lerIntegrityToken("""[null]"""))
        assertNull(ProtocoloDoBotGuard.lerIntegrityToken("""{"error":"x"}"""))
    }

    @Test
    fun `bytes viram Uint8Array sem sinal`() {
        assertEquals("new Uint8Array([0,1,255,128])", ProtocoloDoBotGuard.uint8ArrayJs(byteArrayOf(0, 1, -1, -128)))
    }

    @Test
    fun `token cunhado vira base64 web-safe`() {
        assertEquals(Base64.getUrlEncoder().encodeToString(byteArrayOf(-5, -1, 0, 62)), ProtocoloDoBotGuard.base64DeBytesJs("251,255,0,62"))
        assertNull(ProtocoloDoBotGuard.base64DeBytesJs(""))
        assertNull(ProtocoloDoBotGuard.base64DeBytesJs("1,abc"))
        assertNull(ProtocoloDoBotGuard.base64DeBytesJs("1,300"))
    }

    @Test
    fun `visitor_id pelo cliente web e visitorData da resposta`() {
        val corpo = JsonParser.parseString(ProtocoloDoBotGuard.corpoDoVisitorId()).asJsonObject
        assertEquals("WEB", corpo["context"].asJsonObject["client"].asJsonObject["clientName"].asString)

        assertEquals("CgtVSD%3D", ProtocoloDoBotGuard.lerVisitorData("""{"responseContext":{"visitorData":"CgtVSD%3D"}}"""))
        assertNull(ProtocoloDoBotGuard.lerVisitorData("""{"responseContext":{}}"""))
        assertNull(ProtocoloDoBotGuard.lerVisitorData("nada"))
    }
}
