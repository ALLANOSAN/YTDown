package com.example.ytdown.services

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.example.ytdown.core.artwork.PythonMetadataBridge
import com.example.ytdown.core.domain.DownloadItemEntity
import com.example.ytdown.core.infrastructure.StorageResolver
import com.example.ytdown.core.infrastructure.persistence.DownloadDao
import com.example.ytdown.core.media.MediaImportProcessor
import com.example.ytdown.utils.LocalLogger
import com.example.ytdown.utils.MetadataUtils
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Escaneia o sistema de arquivos em busca de músicas órfãs e remove do banco
 * itens cujo arquivo foi deletado fora do app.
 */
@Singleton
class FileSystemScannerService @Inject constructor(
    private val storage: StorageResolver,
    private val downloadDao: DownloadDao,
    private val folderService: MusicFolderService,
    private val importProcessor: MediaImportProcessor,
    private val pythonMetadataBridge: PythonMetadataBridge,
    @param:ApplicationContext private val context: Context
) {
    private val audioExtensions = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac")

    suspend fun scanAndRegisterOrphans(onProgress: (String) -> Unit = {}): Int = withContext(Dispatchers.IO) {
        // Uma leitura do banco para o scan inteiro: por arquivo eram N queries contra um
        // retrato que envelhecia, e dois arquivos iguais no mesmo scan escapavam da deduplicação.
        val snapshot = downloadDao.getAllDownloadsSync()
        val dbPaths = snapshot.flatMap {
            listOfNotNull(it.outputPath.takeIf(String::isNotBlank), it.exportedPath?.takeIf(String::isNotBlank))
        }.toSet()
        val known = snapshot.mapNotNullTo(mutableSetOf()) { item ->
            val file = File(item.outputPath)
            if (item.outputPath.isNotBlank() && file.exists()) item.title.lowercase() to file.length() else null
        }

        val audioDir = storage.privateDownloadsDir(isAudio = true)
        var registered = if (audioDir.exists()) scanPhysicalDir(audioDir, dbPaths, known, onProgress) else 0
        folderService.folders.value.forEach { path ->
            if (path.startsWith("content://")) {
                registered += scanDocumentTree(path, dbPaths, known, onProgress)
            } else {
                val dir = File(path)
                if (dir.exists() && dir.isDirectory) registered += scanPhysicalDir(dir, dbPaths, known, onProgress)
            }
        }
        registered
    }

    private suspend fun scanPhysicalDir(
        dir: File,
        dbPaths: Set<String>,
        known: MutableSet<Pair<String, Long>>,
        onProgress: (String) -> Unit
    ): Int {
        onProgress("Escaneando: ${dir.name}")
        // Sem guard de mtime: o do diretório só muda com os filhos DIRETOS, e música nova em
        // Artista/Album/ nunca era detectada. O filtro por dbPaths já evita reescrever o banco.
        val orphans = findAudioFiles(dir).filter { it.absolutePath !in dbPaths }
        orphans.forEach { file ->
            onProgress("Adicionando: ${file.name}")
            registerOrphan(
                file.absolutePath, file.nameWithoutExtension, file.extension,
                file.lastModified(), known, file.length(),
            )
        }
        return orphans.size
    }

    private suspend fun scanDocumentTree(
        uriString: String,
        dbPaths: Set<String>,
        known: MutableSet<Pair<String, Long>>,
        onProgress: (String) -> Unit
    ): Int {
        var registered = 0
        try {
            val rootDoc = DocumentFile.fromTreeUri(context, Uri.parse(uriString)) ?: return 0
            onProgress("Escaneando: ${rootDoc.name ?: "Pasta externa"}")
            findAudioDocuments(rootDoc).filter { it.uri.toString() !in dbPaths }.forEach { doc ->
                onProgress("Adicionando: ${doc.name}")
                val name = doc.name ?: "Sem nome"
                registerOrphan(
                    doc.uri.toString(), name.substringBeforeLast("."), name.substringAfterLast(".", "mp3"),
                    doc.lastModified(), known, doc.length(),
                )
                registered++
            }
        } catch (e: Exception) {
            LocalLogger.error("Erro ao escanear DocumentTree: $uriString", e, TAG)
        }
        return registered
    }

    private fun findAudioDocuments(root: DocumentFile): List<DocumentFile> {
        val files = root.listFiles()
        // Pasta com .nomedia é ignorada (padrão Android)
        if (files.any { it.name == ".nomedia" }) return emptyList()
        return files.flatMap { file ->
            when {
                file.isDirectory -> findAudioDocuments(file)
                file.isFile && audioExtensions.any { (file.name?.lowercase() ?: "").endsWith(".$it") } -> listOf(file)
                else -> emptyList()
            }
        }
    }

    private suspend fun registerOrphan(
        path: String,
        nameWithoutExtension: String,
        extension: String,
        lastModified: Long,
        known: MutableSet<Pair<String, Long>>,
        size: Long,
    ) {
        val title = MetadataUtils.cleanFilenameTitle(nameWithoutExtension)
        // Uma chave só, caminho comum ou SAF: título + tamanho. Em SAF o tamanho vem do
        // próprio DocumentFile (uma query no provedor; 0 quando ele não informa) e aí
        // cai no mtime, que é o mesmo para o mesmo arquivo por dois caminhos e
        // diferente entre álbuns. Sem nenhum dos dois não há o que comparar: registra e
        // não dedupe — nunca deduplica só pelo título, que fundiria "Intro" de álbuns.
        val chave = title.lowercase() to if (size > 0) size else lastModified
        if ((size > 0 || lastModified > 0) && !known.add(chave)) return

        val meta = pythonMetadataBridge.readExistingMetadata(path)
            .takeIf { m -> listOf("title", "artist", "album").all { !m[it].isNullOrBlank() } }

        // Registro rápido no banco (mostra na biblioteca imediatamente)
        val item = DownloadItemEntity(
            id = "orphan_${UUID.randomUUID().toString().take(8)}",
            url = "",
            title = meta?.get("title") ?: MetadataUtils.toTitleCase(title),
            type = 0,
            format = extension,
            quality = "128",
            outputPath = path,
            status = "completed",
            progress = 1.0,
            createdAt = lastModified,
            artist = meta?.get("artist") ?: MetadataUtils.guessArtistFromTitle(title) ?: "Desconhecido",
            album = meta?.get("album") ?: "YTDown"
        )
        downloadDao.upsert(item)

        // Pipeline completo de metadados; process() resolve SAF sozinho e propaga pelo downloadId.
        try {
            if (path.startsWith("content://") || File(path).exists()) {
                LocalLogger.debug("Enrichment completo para: $title", tag = TAG)
                importProcessor.process(path, title, downloadId = item.id)
            }
        } catch (e: Exception) {
            LocalLogger.warning("Enrichment falhou para $title: ${e.message}", tag = TAG)
        }
    }

    private fun findAudioFiles(dir: File): List<File> {
        val files = dir.listFiles() ?: return emptyList()
        // Pasta com .nomedia é ignorada (padrão Android), e as do WhatsApp também.
        if (files.any { it.name == ".nomedia" } || dir.absolutePath.contains("WhatsApp", ignoreCase = true)) {
            return emptyList()
        }
        return files.flatMap { file ->
            when {
                file.isDirectory -> findAudioFiles(file)
                file.isFile && file.extension.lowercase() in audioExtensions -> listOf(file)
                else -> emptyList()
            }
        }
    }

    /**
     * Remove do banco itens cujo arquivo físico não existe mais. Nunca apaga item SAF
     * (permissão pode estar revogada por um tempo), download do app (url não vazia), nem
     * nada quando não há pasta monitorada (pode ser timing do startup).
     */
    suspend fun removeStaleEntries(): Int = withContext(Dispatchers.IO) {
        if (folderService.folders.value.isEmpty()) {
            LocalLogger.debug("Nenhuma pasta monitorada — skip removeStaleEntries", tag = TAG)
            return@withContext 0
        }
        val stale = downloadDao.getAllDownloadsSync().filter { item ->
            item.status == "completed" && item.url.isNullOrBlank() && item.outputPath.isNotBlank() &&
                !item.outputPath.startsWith("content://") && !File(item.outputPath).exists()
        }
        stale.forEach { item ->
            downloadDao.delete(item)
            LocalLogger.debug("Entrada removida (arquivo físico não existe): ${item.title}", tag = TAG)
        }
        if (stale.isNotEmpty()) LocalLogger.debug("removeStaleEntries: ${stale.size} itens removidos", tag = TAG)
        stale.size
    }

    /**
     * Restaura o exportedPath de downloads antigos procurando o arquivo nas pastas
     * monitoradas: "cura" músicas que pararam de tocar após migrações ou perda de permissão.
     */
    suspend fun repairDownloadedItems(): Int = withContext(Dispatchers.IO) {
        val completedDownloads = downloadDao.getAllDownloadsSync().filter {
            it.status == "completed" && (it.exportedPath.isNullOrBlank() || !isPathAccessible(it.exportedPath))
        }
        if (completedDownloads.isEmpty()) return@withContext 0

        val monitoredFolders = folderService.folders.value.filter { it.startsWith("content://") }
        completedDownloads.count { item ->
            val foundFile = monitoredFolders.firstNotNullOfOrNull { folderUri ->
                DocumentFile.fromTreeUri(context, Uri.parse(folderUri))?.let { findFileInTree(it, item.title, item.format) }
            } ?: return@count false
            downloadDao.upsert(item.copy(exportedPath = foundFile.uri.toString()))
            LocalLogger.debug("Item reparado: ${item.title} -> ${foundFile.uri}", tag = TAG)
            true
        }
    }

    private fun isPathAccessible(path: String): Boolean = try {
        if (path.startsWith("content://")) {
            DocumentFile.fromSingleUri(context, Uri.parse(path))?.exists() == true
        } else {
            File(path).exists()
        }
    } catch (e: Exception) {
        false
    }

    private fun findFileInTree(root: DocumentFile, title: String, extension: String): DocumentFile? {
        val files = root.listFiles()
        // Match exato de verdade, não startsWith: o resultado vira `exportedPath`, alvo de toda
        // escrita posterior, e "Behold" se ligava ao arquivo de "Behold the Man".
        val arquivos = files.filter { it.isFile }
        FileMatch.escolher(arquivos.mapNotNull { it.name }, title, extension)
            ?.let { escolhido -> arquivos.find { it.name == escolhido } }
            ?.let { return it }
        return files.filter { it.isDirectory }.firstNotNullOfOrNull { findFileInTree(it, title, extension) }
    }

    /** Scan completo: registra órfãos, repara links quebrados e remove entradas obsoletas. */
    suspend fun fullSync(onProgress: (String) -> Unit = {}): Triple<Int, Int, Int> =
        Triple(scanAndRegisterOrphans(onProgress), repairDownloadedItems(), removeStaleEntries())

    private companion object {
        const val TAG = "FileSystemScanner"
    }
}
