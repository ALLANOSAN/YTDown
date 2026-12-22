package com.example.ytdown.core.infrastructure

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.PowerManager
import android.os.Process
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.ytdown.MainActivity
import com.example.ytdown.core.audio.BassMediaSessionAdapter
import com.example.ytdown.core.audio.PlaybackActionDispatcherImpl
import com.example.ytdown.core.audio.PlaybackController
import com.example.ytdown.utils.LocalLogger
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Serviço de reprodução BASS + Media3 MediaSessionService: MediaSession (Now Bar do Android 16),
 * notificação gerenciada pelo Media3 e botões de mídia (Bluetooth, fone). Mantém a proteção
 * Xiaomi/HyperOS (WakeLock, auto-restart) e a pausa ao desconectar o fone.
 */
@AndroidEntryPoint
@OptIn(UnstableApi::class)
class MediaPlaybackService : MediaSessionService() {

    companion object {
        private const val TAG = "MediaPlaybackService"
        const val CHANNEL_ID = "ytdown_playback_channel"
    }

    @Inject
    lateinit var playbackController: PlaybackController

    @Inject
    lateinit var actionDispatcher: PlaybackActionDispatcherImpl

    @Inject
    lateinit var bassAdapter: BassMediaSessionAdapter

    @Inject
    lateinit var musicPlayerManager: MusicPlayerManager

    private var mediaSession: MediaSession? = null
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var wakeLock: PowerManager.WakeLock? = null
    private var wakeLockJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel(CHANNEL_ID, "YTDown Reprodução", "Controles de reprodução de áudio", quiet = true)
        // Canal que o DefaultMediaNotificationProvider usa por padrão
        createNotificationChannel(DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID, "YTDown Mídia", "Controles de mídia")
        setMediaNotificationProvider(DefaultMediaNotificationProvider(this))

        mediaSession = MediaSession.Builder(this, bassAdapter)
            .setSessionActivity(
                PendingIntent.getActivity(
                    this, 0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()
        setupXiaomiProtection()
        setupHeadsetReceiver()
        manageWakeLock()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession.takeIf { controllerInfo.uid == Process.myUid() || controllerInfo.uid == Process.SYSTEM_UID }

    private fun setupXiaomiProtection() {
        // WakeLock para manter a CPU ativa durante a reprodução
        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "YTDown::MediaPlaybackWakeLock")
                .apply { setReferenceCounted(false) }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to create WakeLock: ${e.message}")
        }

        val filter = IntentFilter().apply {
            addAction("android.intent.action.QUICKBOOT_POWERON")
            addAction("com.qualcomm.qti.intent.action.WAKE_LOCK_TIMEOUT")
            addAction("android.intent.action.BOOT_COMPLETED")
        }
        try {
            // RECEIVER_EXPORTED é obrigatório desde o Android 14: QUICKBOOT_POWERON e WAKE_LOCK_TIMEOUT vêm do
            // sistema/OEM e não são protected broadcasts. Sem a flag o registro lançava SecurityException.
            ContextCompat.registerReceiver(this, quickBootReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register auto-restart receiver: ${e.message}")
        }
    }

    private val quickBootReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            Log.d(TAG, "QuickBoot action: ${intent?.action}")
            if (playbackController.uiState.value.isPlaying && mediaSession == null) {
                Log.d(TAG, "Service was killed - attempting auto-restart")
                try {
                    actionDispatcher.play()
                } catch (e: Exception) {
                    LocalLogger.error("Auto-restart failed: ${e.message}", tag = TAG)
                }
            }
        }
    }

    private fun setupHeadsetReceiver() {
        val intentFilter = IntentFilter(Intent.ACTION_HEADSET_PLUG).apply {
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        }
        try {
            registerReceiver(headsetReceiver, intentFilter)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register headset receiver: ${e.message}")
        }
    }

    private val headsetReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_HEADSET_PLUG -> {
                    // HEADSET_PLUG é sticky: ao registrar chega o último estado (state=0 se um fone foi
                    // tirado desde o boot) e a música pausava logo depois de começar.
                    if (isInitialStickyBroadcast) return
                    if (intent.getIntExtra("state", -1) == 0) {
                        Log.d(TAG, "Headset disconnected - pausing")
                        actionDispatcher.pause()
                    }
                }
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                    Log.d(TAG, "Audio becoming noisy - pausing")
                    actionDispatcher.pause()
                }
            }
        }
    }

    /** [quiet] = também sem luz e sem vibração (o canal de reprodução próprio). */
    private fun createNotificationChannel(id: String, name: String, descricao: String, quiet: Boolean = false) {
        val channel = NotificationChannel(id, name, NotificationManager.IMPORTANCE_LOW).apply {
            description = descricao
            setSound(null, null)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setShowBadge(false)
            if (quiet) {
                enableLights(false)
                enableVibration(false)
            }
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /**
     * Segura o WakeLock enquanto toca (renovando a cada 8 min, antes do timeout de 10 min) e o
     * solta ao pausar para economizar bateria.
     */
    private fun manageWakeLock() {
        wakeLockJob?.cancel()
        wakeLockJob = serviceScope.launch {
            playbackController.uiState
                .map { it.isPlaying }
                .distinctUntilChanged()
                .collect { isPlaying ->
                    if (!isPlaying) return@collect
                    acquireWakeLock()
                    val renewalJob = launch {
                        while (isActive) {
                            delay(8 * 60 * 1000L)
                            if (!playbackController.uiState.value.isPlaying) break
                            releaseWakeLock()
                            acquireWakeLock()
                        }
                    }
                    // Aguarda pausar para cancelar a renovação
                    try {
                        playbackController.uiState.first { !it.isPlaying }
                    } finally {
                        renewalJob.cancel()
                        releaseWakeLock()
                    }
                }
        }
    }

    private fun acquireWakeLock() {
        val lock = wakeLock ?: return
        if (lock.isHeld) return
        try {
            lock.acquire(10 * 60 * 1000L) // o Android exige timeout
        } catch (e: Exception) {
            Log.w(TAG, "WakeLock acquire failed: ${e.message}")
        }
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        if (!lock.isHeld) return
        try {
            lock.release()
        } catch (e: Exception) {
            Log.w(TAG, "WakeLock release failed: ${e.message}")
        }
    }

    override fun onDestroy() {
        releaseWakeLock()
        wakeLockJob?.cancel()
        // Podem não estar registrados
        runCatching { unregisterReceiver(headsetReceiver) }
        runCatching { unregisterReceiver(quickBootReceiver) }
        serviceScope.cancel()
        // Só a sessão é liberada: o BassMediaSessionAdapter é @Singleton e um SimpleBasePlayer liberado
        // ignora todo comando — com o serviço recriado, notificação, lock screen e Bluetooth paravam.
        mediaSession?.release()
        mediaSession = null
        musicPlayerManager.saveCurrentPositionNow()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Salva a posição sempre: o app foi fechado, mas o serviço pode continuar vivo tocando
        musicPlayerManager.saveCurrentPositionNow()
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }
}
