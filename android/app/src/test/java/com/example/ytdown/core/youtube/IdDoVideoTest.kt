package com.example.ytdown.core.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** O token de player e amarrado ao id do video: id errado = token que o YouTube recusa. */
class IdDoVideoTest {

    @Test
    fun `watch com v em qualquer posicao`() {
        assertEquals("dQw4w9WgXcQ", IdDoVideo.de("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", IdDoVideo.de("https://m.youtube.com/watch?feature=share&v=dQw4w9WgXcQ&t=10"))
        assertEquals("dQw4w9WgXcQ", IdDoVideo.de("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVM"))
    }

    @Test
    fun `link curto shorts embed e live`() {
        assertEquals("dQw4w9WgXcQ", IdDoVideo.de("https://youtu.be/dQw4w9WgXcQ?si=abc"))
        assertEquals("a-b_c1234XY", IdDoVideo.de("https://www.youtube.com/shorts/a-b_c1234XY"))
        assertEquals("dQw4w9WgXcQ", IdDoVideo.de("https://www.youtube.com/embed/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", IdDoVideo.de("https://www.youtube.com/live/dQw4w9WgXcQ?feature=x"))
    }

    @Test
    fun `sem id valido devolve null`() {
        assertNull(IdDoVideo.de("https://www.youtube.com/playlist?list=PL123"))
        assertNull(IdDoVideo.de("https://www.youtube.com/watch?v=curto"))
        assertNull(IdDoVideo.de("https://exemplo.com/watch?v=dQw4w9WgXcQ"))
        assertNull(IdDoVideo.de(""))
    }
}
