package com.example.ytdown.core.business

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** [MemoriaDoReparo] em SharedPreferences: sobrevive ao app fechado e ao celular reiniciado. */
class MemoriaDoReparoPrefs @Inject constructor(
    @param:ApplicationContext context: Context,
) : MemoriaDoReparo {
    private val prefs = context.getSharedPreferences("manutencao", Context.MODE_PRIVATE)

    override fun conferidos(): Set<String> = prefs.getStringSet(CHAVE, emptySet()).orEmpty().toSet()

    override fun marcar(id: String) {
        prefs.edit().putStringSet(CHAVE, conferidos() + id).apply()
    }

    override fun esquecer() {
        prefs.edit().remove(CHAVE).apply()
    }

    private companion object {
        const val CHAVE = "reparo_conferidos"
    }
}

class ConectividadeAndroid @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : Conectividade {
    override fun temInternet(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val rede = cm.activeNetwork ?: return false
        return cm.getNetworkCapabilities(rede)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }
}
