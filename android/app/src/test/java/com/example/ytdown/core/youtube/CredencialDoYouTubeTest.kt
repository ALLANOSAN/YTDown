package com.example.ytdown.core.youtube

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Contrato com o Python (download_video, parametro credencial_json). */
class CredencialDoYouTubeTest {

    @Test
    fun `json com as quatro chaves combinadas`() {
        val json = JsonParser.parseString(
            CredencialDoYouTube("VD%3D", "gvs-token", "player\"token", "android-token").paraJson(),
        ).asJsonObject

        assertEquals("VD%3D", json["visitor_data"].asString)
        assertEquals("gvs-token", json["po_token_gvs"].asString)
        assertEquals("player\"token", json["po_token_player"].asString)
        assertEquals("android-token", json["po_token_android"].asString)
    }

    @Test
    fun `sem token de player ou de integridade vai null explicito`() {
        val json = JsonParser.parseString(CredencialDoYouTube("VD", "GVS", null).paraJson()).asJsonObject

        assertTrue(json.has("po_token_player"))
        assertTrue(json["po_token_player"].isJsonNull)
        assertTrue(json.has("po_token_android"))
        assertTrue(json["po_token_android"].isJsonNull)
    }

    @Test
    fun `toString nao vaza o token inteiro`() {
        val texto = CredencialDoYouTube(
            "VISITORDATA123", "GVSTOKEN123456789", "PLAYERTOKEN987654", "ANDROIDTOKEN555555",
        ).toString()

        assertFalse(texto.contains("GVSTOKEN123456789"))
        assertFalse(texto.contains("PLAYERTOKEN987654"))
        assertFalse(texto.contains("ANDROIDTOKEN555555"))
        assertTrue(texto.contains("GVSTOK"))
        assertTrue(texto.contains("ANDROI"))
    }
}
