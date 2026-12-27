package com.example.ytdown.core.infrastructure.work

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.*
import com.example.ytdown.core.business.DownloadEngine
import com.example.ytdown.core.business.DownloadRepository
import com.example.ytdown.core.domain.*
import com.example.ytdown.core.infrastructure.NotificationHelper
import com.example.ytdown.core.youtube.FornecedorDePoToken
import com.example.ytdown.core.youtube.IdDoVideo
import com.example.ytdown.services.StorageService
import com.example.ytdown.utils.LocalLogger
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.*
import java.io.File

@HiltWorker
class DownloadWorker
@AssistedInject
constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val repository: DownloadRepository,
    private val engine: DownloadEngine,
    private val preferencias: PreferenciasDeDownload,
    private val poToken: FornecedorDePoToken,
) : CoroutineWorker(context, params) {

    private val notificationHelper = NotificationHelper(context)
    private val notificacoes = NotificacoesDaFila(notificationHelper)

    private val wakeLock = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "YTDown:DownloadLock")

    @Suppress("DEPRECATION")
    private val wifiLock = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
        .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "YTDown:WiFiLock")

    private val progressScope = CoroutineScope(Dispatchers.IO + Job())

    // Por musica: com varias baixando juntas, um contador unico misturava o progresso de todas.
    private val progressos = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val ultimaGravacao = java.util.concurrent.ConcurrentHashMap<String, Long>()

    override suspend fun doWork(): Result {
        // Libera itens travados de um worker anterior abortado
        runCatching { repository.resetStuckDownloading() }

        wakeLock.acquire(LOCK_TIMEOUT)
        wifiLock.acquire()
        setForeground(createForegroundInfo())

        return try {
            val count = ExecutorDeFila(preferencias.simultaneos(emWifi())).executar(
                reservar = {
                    // Marca "downloading" ANTES de ocupar a vaga (o proximo ja nao o ve), num UPDATE
                    // atomico: regravar a linha lida apagava a capa que chegasse no meio.
                    repository.reservarProximo()
                },
                processar = { item ->
                    // Re-adquire os locks caso tenham expirado durante a fila longa
                    if (!wakeLock.isHeld) wakeLock.acquire(LOCK_TIMEOUT)
                    if (!wifiLock.isHeld) wifiLock.acquire()
                    processItem(item)
                },
            )
            Log.d(FLOW, "Fila concluída. Itens processados: $count")
            Result.success()
        } catch (e: CancellationException) {
            LocalLogger.debug("Worker CANCELADO — encerrando fila (itens pendentes podem ser reagendados)", tag = FLOW)
            Result.failure()
        } catch (e: Exception) {
            LocalLogger.error("Erro inesperado no Worker: ${e.message}", e, FLOW)
            Result.failure()
        } finally {
            progressScope.cancel()
            // Parado pelo WorkManager (rede caiu): nenhuma "Música X 45%" fica presa na barra.
            notificacoes.largarTodas()
            ultimaGravacao.clear()
            if (wakeLock.isHeld) wakeLock.release()
            if (wifiLock.isHeld) wifiLock.release()
        }
    }

    /** Wi-Fi (ou cabo) ou dados moveis: cada um tem o seu numero de downloads simultaneos. */
    private fun emWifi(): Boolean {
        val cm = applicationContext.getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        val rede = cm.getNetworkCapabilities(cm.activeNetwork) ?: return true
        return !rede.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
    }

    /** Baixa UM item da fila e grava o status; falha pontual não para a fila (só o cancelamento). */
    private suspend fun processItem(item: DownloadItemEntity) {
        val id = item.id
        val title = item.title.ifBlank { "Download" }
        val metadata = MediaMetadata(MediaTitle(title), item.artist?.let { ArtistName(it) }, item.album?.let { AlbumName(it) })
        progressos[id] = 0
        notificacoes.comecar(id, title)

        // PO token do BotGuard (como o SnapTube): passa pelo bot-check do IP marcado. Sem ele (null,
        // timeout de 15 s) o yt-dlp tenta sozinho, como antes.
        val credencial = IdDoVideo.de(item.url)?.let { poToken.obter(it) }
        // A capa do lote (CapaEmParalelo) pode chegar depois da reserva; o PO token leva segundos,
        // então relê aqui: antes, o arquivo saía com a miniatura do YouTube.
        val capa = try {
            repository.capaAtual(id) ?: item.artworkUrl
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LocalLogger.debug("Capa do banco ilegível para $title: ${e.message}", tag = FLOW)
            item.artworkUrl
        }
        val downloadOptions = DownloadOptions(
            type = if (item.type == 0) DownloadType.AUDIO else DownloadType.VIDEO,
            format = item.format.ifBlank { "mp3" },
            quality = item.quality.ifBlank { "192" },
            conexoes = preferencias.conexoes,
            credencial = credencial,
        )

        // Sempre no cache privado (fora dele o Python levava Permission Denied), uma pasta por musica:
        // baixando varias juntas, duas com o mesmo nome se sobrescreveriam na pasta comum.
        val tempDownloadDir = File(applicationContext.cacheDir, "downloads/$id").apply { if (!exists()) mkdirs() }

        try {
            val downloadResult = withTimeoutOrNull(30 * 60 * 1000L) {
                engine.downloadAndTag(VideoUrl(item.url), tempDownloadDir, metadata, downloadOptions, capa) { progress ->
                    if (!progressScope.isActive) return@downloadAndTag
                    if (progressos.put(id, progress) != progress) progressScope.launch { updateProgress(id, title, progress) }
                }
            }
            if (downloadResult == null) {
                LocalLogger.error("Timeout de 30 min atingido para $title!", tag = FLOW)
                return updateFinalStatus(id, success = false)
            }
            val tempFilePath = downloadResult.outputPath
            if (!downloadResult.exitCode.isSuccess() || tempFilePath == null) {
                LocalLogger.error("Download falhou no engine para $title.", tag = FLOW)
                return updateFinalStatus(id, success = false)
            }
            exportar(item, title, metadata, downloadOptions, tempFilePath)
        } catch (e: CancellationException) {
            // Item cancelado interrompe o worker inteiro (o resto da fila fica "pending")
            LocalLogger.debug("Item cancelado: $title", tag = FLOW)
            throw e
        } catch (e: Exception) {
            LocalLogger.error("Erro no item $title: ${e.message}", e, FLOW)
            updateFinalStatus(id, success = false)
        } finally {
            // Sem status final (cancelado no meio): a notificação "ongoing" sai daqui.
            notificacoes.largar(id)
            progressos.remove(id)
            ultimaGravacao.remove(id)
            tempDownloadDir.deleteRecursively()
        }
    }

    /**
     * Do cache privado para a coleção pública. Álbum, ano, faixa e capa NÃO são buscados aqui (levava
     * 10-42 s por música e a fila esperava): o EnriquecimentoWorker grava as tags na URI exportada.
     */
    private suspend fun exportar(
        item: DownloadItemEntity,
        title: String,
        metadata: MediaMetadata,
        downloadOptions: DownloadOptions,
        tempFilePath: String
    ) {
        val id = item.id
        val mediaType = StorageMediaType(if (downloadOptions.type == DownloadType.AUDIO) "audio" else "video")
        try {
            // Sem Activity (contexto da aplicação) o seletor do SAF nunca abre: o fallback interativo só escondia a falha.
            val exportedUri = StorageService.getInstance().exportToPublicCollection(
                context = applicationContext,
                sourcePath = StoragePath(tempFilePath),
                displayName = File(tempFilePath).name,
                mediaType = mediaType,
                mimeType = StorageMimeType(if (mediaType.isAudio()) "audio/*" else "video/*"),
                allowUserInteractionFallback = false
            )
            File(tempFilePath).delete()
            if (exportedUri == null) {
                // Antes apagava o arquivo e marcava "concluído" mesmo assim.
                LocalLogger.error("Exportação falhou para $title — marcado como falha", tag = "STORAGE_DEBUG")
                return updateFinalStatus(id, success = false)
            }
            updateFinalStatus(id, success = true, outputPath = item.outputPath, exportedPath = exportedUri.toString())
            EnriquecimentoWorker.enfileirar(
                WorkManager.getInstance(applicationContext),
                PedidoDeEnriquecimento.de(id, exportedUri.toString(), title, metadata.artist?.value, metadata.album?.value),
            )
        } catch (e: Exception) {
            LocalLogger.error("Falha ao exportar para MediaStore: ${e.message}", tag = "STORAGE_DEBUG")
            updateFinalStatus(id, success = false)
        }
    }

    // Id fixo: o resumo do grupo e a notificacao dona do servico; cada musica tem a sua por baixo.
    private fun createForegroundInfo() = ForegroundInfo(
        NOTIF_ID,
        notificationHelper.resumoDoGrupo(),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
    )

    private suspend fun updateProgress(id: String, title: String, progress: Int) {
        // Coroutine atrasada, depois do status final: não grava nem repinta.
        if (!notificacoes.ativa(id)) return
        val currentTime = System.currentTimeMillis()
        if (currentTime - (ultimaGravacao[id] ?: 0L) > 1000 || progress >= 100) {
            // Atômico e só com status "downloading": ler-e-regravar corria contra o status final.
            repository.updateProgress(id, progress.toDouble() / 100.0)
            ultimaGravacao[id] = currentTime
        }
        // Notificacao da musica no mesmo ritmo da gravacao no banco: o Android descarta atualizacoes demais.
        if (ultimaGravacao[id] == currentTime) notificacoes.progresso(id, title, progress)
    }

    private suspend fun updateFinalStatus(
        id: String,
        success: Boolean,
        outputPath: String? = null,
        exportedPath: String? = null
    ) {
        val item = repository.find(id) ?: return
        notificacoes.terminar(id, item.title.ifBlank { "Download" }, ok = success)
        repository.persist(
            item.copy(
                status = if (success) "completed" else "failed",
                progress = if (success) 1.0 else 0.0,
                outputPath = outputPath?.takeIf { it.isNotBlank() } ?: item.outputPath,
                exportedPath = exportedPath ?: item.exportedPath
            )
        )
    }

    companion object {
        private const val NOTIF_ID = 1001

        private const val FLOW = "DOWNLOAD_FLOW"

        /** Timeout do wakelock, re-adquirido a cada item da fila. */
        private const val LOCK_TIMEOUT = 30L * 60 * 1000
    }
}
