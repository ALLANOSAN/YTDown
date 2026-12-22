package com.example.ytdown.services

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.example.ytdown.core.infrastructure.persistence.DownloadDao
import com.example.ytdown.utils.LocalLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MusicFolderService @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val downloadDao: DownloadDao,
) {
    private val prefs = context.getSharedPreferences("music_folders_prefs", Context.MODE_PRIVATE)

    private val _folders = MutableStateFlow(getPersistedFolders())
    val folders: StateFlow<Set<String>> = _folders.asStateFlow()

    companion object {
        private const val TAG = "MusicFolderService"
        private const val KEY_FOLDERS = "selected_music_folders"
    }

    init {
        // URIs do SAF (content://) podem expirar no Android 11+: remove as que não abrem mais.
        val savedFolders = getPersistedFolders()
        val validFolders = savedFolders.filterTo(mutableSetOf()) { folder ->
            (!folder.startsWith("content://") || isUriValid(folder))
                .also { if (!it) LocalLogger.warning("Pasta expirou e será removida: $folder", tag = TAG) }
        }
        if (validFolders.size != savedFolders.size) {
            salvar(validFolders)
            LocalLogger.debug("Pastas válidas após validação: ${validFolders.size}", tag = TAG)
        }
    }

    private fun getPersistedFolders(): Set<String> = prefs.getStringSet(KEY_FOLDERS, emptySet()) ?: emptySet()

    private fun salvar(folders: Set<String>) {
        prefs.edit().putStringSet(KEY_FOLDERS, folders).apply()
        _folders.value = folders
    }

    /** A árvore ainda abre? getTreeDocumentId lança se a URI não é de árvore; a query, sem acesso. */
    private fun isUriValid(uriString: String): Boolean = try {
        val uri = Uri.parse(uriString)
        DocumentsContract.getTreeDocumentId(uri)
        context.contentResolver.query(uri, null, null, null, null)?.use { it.count >= 0 } ?: false
    } catch (e: Exception) {
        false
    }

    fun addFolder(path: String) {
        // URI do SAF: pede permissão persistente
        if (path.startsWith("content://")) {
            try {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(Uri.parse(path), flags)
                LocalLogger.debug("Permissão persistente adquirida para: $path", tag = TAG)
            } catch (e: Exception) {
                LocalLogger.error("Falha ao adquirir permissão persistente para $path: ${e.message}", tag = TAG)
            }
        }
        val current = getPersistedFolders().toMutableSet()
        if (current.add(path)) {
            salvar(current)
            LocalLogger.debug("Pasta adicionada: $path, total: ${current.size}", tag = TAG)
        }
    }

    fun removeFolder(path: String) {
        val current = getPersistedFolders().toMutableSet()
        if (!current.remove(path)) return
        salvar(current)
        LocalLogger.debug("Pasta removida: $path, total: ${current.size}", tag = TAG)

        // Limpa do banco os itens dessa pasta (sem apagar arquivos físicos)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val normalizedPath = path.trimEnd('/') + "/"
                val toRemove = downloadDao.getAllDownloadsSync().filter { item ->
                    item.status == "completed" &&
                        item.outputPath.isNotBlank() &&
                        item.url.isNullOrBlank() && // só órfãos (pastas adicionadas), não downloads do app
                        outputPathMatchesFolder(item.outputPath, normalizedPath)
                }
                toRemove.forEach { downloadDao.delete(it) }
                LocalLogger.debug("Removidos ${toRemove.size} itens da biblioteca (pasta: $path)", tag = TAG)
            } catch (e: Exception) {
                LocalLogger.error("Erro ao limpar itens da pasta $path: ${e.message}", tag = TAG)
            }
        }
    }

    /** O outputPath pertence à pasta? SAF compara o tree ID; File API, o prefixo com "/". */
    private fun outputPathMatchesFolder(outputPath: String, folderPrefix: String): Boolean {
        if (!folderPrefix.startsWith("content://")) return outputPath.startsWith(folderPrefix)
        return try {
            fun arvore(uri: String) = Uri.parse(uri).path?.substringAfter("/tree/")?.substringBefore("/")
            val folderTree = arvore(folderPrefix.trimEnd('/'))
            folderTree != null && folderTree == arvore(outputPath)
        } catch (e: Exception) {
            false
        }
    }
}
