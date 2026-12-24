package com.example.ytdown.core.infrastructure

import android.app.NotificationManager
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A notificação "em andamento" não pode ser dispensada à mão: precisa de quem a cancele. */
@RunWith(RobolectricTestRunner::class)
// SDK fixo: sem ele o Robolectric (sem manifesto) não acha createNotificationChannel.
@Config(manifest = Config.NONE, sdk = [35])
class NotificationHelperTest {

    private val context = RuntimeEnvironment.getApplication()
    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    @Test
    fun `cancelar tira a notificacao da musica e deixa as outras`() {
        val helper = NotificationHelper(context)
        helper.progresso("a", "Musica A", 45)
        helper.progresso("b", "Musica B", 10)
        assertEquals(2, shadowOf(manager).allNotifications.size)

        helper.cancelar("a")

        val restantes = shadowOf(manager).allNotifications
        assertEquals(1, restantes.size)
        assertEquals("Musica B", restantes.single().extras.getString("android.title"))
    }
}
