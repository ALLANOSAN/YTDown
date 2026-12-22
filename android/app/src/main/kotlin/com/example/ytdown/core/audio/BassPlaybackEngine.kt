package com.example.ytdown.core.audio

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.utils.LocalLogger
import com.un4seen.bass.BASS
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton

/** Motor de reprodução BASS: canais, streams e sincronização. Atualiza o [PlaybackController] direto. */
@Singleton
class BassPlaybackEngine @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val controllerProvider: Lazy<PlaybackController>,
    private val fxEngineProvider: Lazy<BassFXEngine>,
    private val audioFocus: AudioFocusManager
) {
    // Lazy para evitar dependência circular na inicialização
    private val controller: PlaybackController by lazy { controllerProvider.get() }
    private val fxEngine: BassFXEngine by lazy { fxEngineProvider.get() }

    init {
        // O AudioFocusManager é @Singleton e criado antes; os callbacks fecham sobre este objeto.
        audioFocus.onPause = { pause() }
        audioFocus.onResume = { resumeInternal(requestFocus = false) }
        audioFocus.onVolume = { setVolume(it) }
        audioFocus.isPlaying = { controller.uiState.value.isPlaying }
    }

    companion object {
        private const val TAG = "BassPlaybackEngine"
    }

    private var activeChannel = 0
    private val engineScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var progressJob: Job? = null

    private val endSync = BASS.SYNCPROC { _, channel, _, _ ->
        Log.d(TAG, "Fim da reprodução detectado no canal $channel")
        engineScope.launch {
            // Mantém o foco entre faixas: soltar e repedir deixava outro app retomar no meio.
            // O onTrackEnded chama stop() (que devolve o foco) quando a lista acaba.
            stopInternal(abandonFocus = false)
            controller.onTrackEnded()
        }
    }

    /**
     * Inicia a reprodução de uma música (novo stream ou recriação após resume falho).
     * @param resumePositionMs > 0 = retomada: seek após criar o stream, usado quando resume()
     *   falha (PAUSED_DEVICE/BASS_ERROR_START) e o stream é recriado na posição original.
     */
    fun play(item: DownloadItemEntity, resumePositionMs: Long = -1L) {
        val path = validPathOrError(item) ?: return
        stopInternal(abandonFocus = false) // limpa o canal anterior, mantém o foco

        // Sem foco, outro app está no comando — não atropela o áudio dele.
        if (!audioFocus.request(controller.uiState.value.volume)) {
            Log.w(TAG, "Foco de audio negado; play abortado")
            controller.setError("Outro aplicativo esta usando o audio")
            return
        }
        if (!openChannel(path, "Erro ao criar stream")) return
        if (startPlayback(item, resumePositionMs)) return

        val error = BASS.BASS_ErrorGetCode()
        freeChannel()
        if (BassCore.isDeviceRelatedError(error)) {
            Log.w(TAG, "BASS_ChannelPlay device error ($error) — reinitializing BASS...")
            if (BassCore.reinitialize()) {
                val retryChannel = createStream(path)
                if (retryChannel != 0) {
                    activeChannel = retryChannel
                    setupChannel()
                    if (startPlayback(item, resumePositionMs)) return
                    freeChannel()
                }
            }
        }
        val msg = BassErrorMapper.getErrorMessage(error)
        LocalLogger.error("Playback failed definitively: $msg", tag = TAG)
        controller.setError(msg)
    }

    /** Carrega o stream na posição e atualiza a UI sem tocar (restaura o estado sem autoplay). */
    fun prepare(item: DownloadItemEntity, positionMs: Long = 0L) {
        val path = validPathOrError(item) ?: return
        stopInternal(abandonFocus = false) // limpa o canal anterior, mantém o foco
        if (!openChannel(path, "Erro ao criar stream em prepare()")) return

        if (positionMs > 0) BASS.BASS_ChannelSetPosition(activeChannel, bytesAt(positionMs), BASS.BASS_POS_BYTE)
        controller.updateTrack(item)
        controller.updatePlaying(false)
        updateDuration()
        controller.updatePosition(positionMs)
        controller.updateBuffering(false)
    }

    private fun validPathOrError(item: DownloadItemEntity): String? {
        val path = item.exportedPath ?: item.outputPath
        if (path.isBlank()) controller.setError("Caminho de arquivo inválido")
        return path.ifBlank { null }
    }

    /** Cria o stream (reinicializando o BASS uma vez em erro de dispositivo) e configura o canal. */
    private fun openChannel(path: String, errorContext: String): Boolean {
        var channel = createStream(path)
        if (channel == 0) {
            val error = BASS.BASS_ErrorGetCode()
            if (BassCore.isDeviceRelatedError(error)) {
                Log.w(TAG, "Device-related error ($error) ao criar stream, tentando reinicializar BASS...")
                if (BassCore.reinitialize()) channel = createStream(path)
            }
        }
        if (channel == 0) {
            val msg = BassErrorMapper.getErrorMessage(BASS.BASS_ErrorGetCode())
            LocalLogger.error("$errorContext: $msg", tag = TAG)
            controller.setError(msg)
            return false
        }
        activeChannel = channel
        setupChannel()
        return true
    }

    /** Sync de fim, volume e DSP — nesta ordem (o EQ sobrescreve o volume com o preamp). */
    private fun setupChannel() {
        BASS.BASS_ChannelSetSync(activeChannel, BASS.BASS_SYNC_END, 0, endSync, 0)
        BASS.BASS_ChannelSetAttribute(activeChannel, BASS.BASS_ATTRIB_VOL, controller.uiState.value.volume)
        fxEngine.setupEqualizer()
    }

    private fun startPlayback(item: DownloadItemEntity, resumePositionMs: Long): Boolean {
        if (!BASS.BASS_ChannelPlay(activeChannel, false)) return false
        if (resumePositionMs > 0) seekTo(resumePositionMs)
        controller.updateTrack(item)
        controller.updatePlaying(true)
        updateDuration()
        startProgressTracker()
        return true
    }

    private fun freeChannel() {
        BASS.BASS_StreamFree(activeChannel)
        activeChannel = 0
    }

    private fun createStream(path: String): Int = when {
        path.startsWith("content://") -> try {
            // BASS_SAMPLE_FLOAT para processamento 32-bit
            context.contentResolver.openFileDescriptor(Uri.parse(path), "r")
                ?.let { BASS.BASS_StreamCreateFile(it, 0, it.statSize, BASS.BASS_SAMPLE_FLOAT) } ?: 0
        } catch (e: Exception) {
            LocalLogger.error("Erro SAF: ${e.message}", tag = TAG)
            0
        }
        path.startsWith("http") -> BASS.BASS_StreamCreateURL(path, 0, BASS.BASS_SAMPLE_FLOAT, null, null)
        else -> BASS.BASS_StreamCreateFile(path, 0, 0, BASS.BASS_SAMPLE_FLOAT)
    }

    fun pause() {
        if (activeChannel != 0 && BASS.BASS_ChannelPause(activeChannel)) {
            controller.updatePlaying(false)
            controller.updateBuffering(false)
            stopProgressTracker()
        } else {
            Log.w(TAG, "Pause failed, channel may be inactive")
        }
    }

    /** Retomada pedida pelo usuário/UI: garante o foco antes de soar. False = canal morto, recriar. */
    fun resume(): Boolean = resumeInternal(requestFocus = true)

    private fun resumeInternal(requestFocus: Boolean): Boolean {
        // Retomar faixa já preparada não passa pelo play(): sem isto tocava sem foco nenhum.
        if (requestFocus && !audioFocus.request(controller.uiState.value.volume)) {
            Log.w(TAG, "Foco de audio negado; resume abortado")
            return false
        }
        if (activeChannel == 0) {
            Log.w(TAG, "Resume called but no active channel")
            return false
        }
        return when (val isActive = BASS.BASS_ChannelIsActive(activeChannel)) {
            BASS.BASS_ACTIVE_STOPPED, BASS.BASS_ACTIVE_PAUSED ->
                if (BASS.BASS_ChannelPlay(activeChannel, false)) {
                    controller.updatePlaying(true)
                    controller.updateBuffering(false)
                    startProgressTracker()
                    true
                } else {
                    // Sem setError: o caller faz o fallback recriando o stream.
                    LocalLogger.error("Resume failed, error: ${BASS.BASS_ErrorGetCode()}", tag = TAG)
                    false
                }
            BASS.BASS_ACTIVE_PAUSED_DEVICE -> {
                // Dispositivo dormiu na pausa (ex.: BT A2DP suspenso). Free + Init acorda o BT antes do
                // fallback recriar o stream; sem isso o ChannelPlay "tocava" mudo e disparava o endSync.
                Log.w(TAG, "Resume: PAUSED_DEVICE — reinicializando BASS para forçar wake-up do BT A2DP")
                BassCore.reinitialize()
                activeChannel = 0 // handle inválido após BASS_Free
                false
            }
            BASS.BASS_ACTIVE_PLAYING -> true
            else -> {
                Log.w(TAG, "Resume: channel in unexpected state $isActive")
                false
            }
        }
    }

    /** True se há uma música carregada e pronta para reprodução. */
    fun hasLoadedTrack(): Boolean = activeChannel != 0 && controller.currentTrack != null

    /** Parada definitiva: libera o canal e devolve o foco de áudio. */
    fun stop() = stopInternal(abandonFocus = true)

    /** Troca de faixa libera o canal mas mantém o foco; no pause o foco fica para o resume voltar sozinho. */
    private fun stopInternal(abandonFocus: Boolean) {
        if (activeChannel != 0) {
            BASS.BASS_ChannelStop(activeChannel)
            freeChannel()
        }
        controller.updatePlaying(false)
        controller.updatePosition(0L)
        stopProgressTracker()
        if (abandonFocus) audioFocus.abandon()
    }

    fun seekTo(posMs: Long) {
        if (activeChannel != 0 && BASS.BASS_ChannelSetPosition(activeChannel, bytesAt(posMs), BASS.BASS_POS_BYTE)) {
            controller.updatePosition(posMs)
        }
    }

    private fun bytesAt(posMs: Long): Long = BASS.BASS_ChannelSeconds2Bytes(activeChannel, posMs / 1000.0)

    private fun millisOf(bytes: Long): Long = (BASS.BASS_ChannelBytes2Seconds(activeChannel, bytes) * 1000).toLong()

    private fun updateDuration() {
        if (activeChannel != 0) {
            controller.updateDuration(millisOf(BASS.BASS_ChannelGetLength(activeChannel, BASS.BASS_POS_BYTE)))
        }
    }

    private fun startProgressTracker() {
        stopProgressTracker()
        progressJob = engineScope.launch {
            val fftBuffer = ByteBuffer.allocateDirect(1024)
            val fftArray = FloatArray(64)
            while (isActive) {
                if (activeChannel != 0) {
                    val bytes = BASS.BASS_ChannelGetPosition(activeChannel, BASS.BASS_POS_BYTE)
                    controller.updateBuffering(BASS.BASS_ChannelIsActive(activeChannel) == BASS.BASS_ACTIVE_STALLED)
                    controller.updatePosition(millisOf(bytes))
                    // FFT de 64 bandas para o visualizador
                    BASS.BASS_ChannelGetData(activeChannel, fftBuffer, BASS.BASS_DATA_FFT512)
                    fftBuffer.asFloatBuffer().get(fftArray)
                    controller.updateSpectrum(fftArray.copyOf())
                    fftBuffer.clear()
                }
                delay(50) // 20 FPS
            }
        }
    }

    private fun stopProgressTracker() {
        progressJob?.cancel()
        progressJob = null
    }

    /** FFT para o visualizador (1024 floats). */
    fun getFftData(buffer: ByteBuffer) {
        if (activeChannel != 0) BASS.BASS_ChannelGetData(activeChannel, buffer, BASS.BASS_DATA_FFT2048)
    }

    fun setVolume(volume: Float) {
        if (activeChannel != 0) BASS.BASS_ChannelSetAttribute(activeChannel, BASS.BASS_ATTRIB_VOL, volume)
        controller.updateVolume(volume)
    }

    fun getActiveChannel(): Int = activeChannel
}
