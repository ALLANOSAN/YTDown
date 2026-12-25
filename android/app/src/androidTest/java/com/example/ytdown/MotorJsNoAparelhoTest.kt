package com.example.ytdown

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.example.ytdown.core.youtube.MotorJsDaWebView
import com.example.ytdown.core.youtube.PoTokenPelaWebView
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * O yt-dlp resolvendo os desafios de JavaScript do YouTube na WebView (V8 com JIT) contra o QuickJS
 * embutido, no aparelho. Cada medição faz um extract_info sem baixar e sem cache do yt-dlp (o pior caso:
 * primeira música de cada player) e vai para o logcat, tag MotorJsNoAparelho:
 *
 *  - envio: só o transporte, um script de ~3,5 MB pelo evaluateJavascript;
 *  - webview: só a ponte como motor (QuickJS fora);
 *  - quickjs: só o libqjs_exe.so (WebView desligada no extractor_args);
 *  - credencial: WebView + PO token do PoTokenPelaWebView + mweb somado aos clientes padrão.
 *
 * `-e video ID` troca o vídeo. Rodar à mão com am instrument (connectedAndroidTest desinstala o app).
 */
class MotorJsNoAparelhoTest {

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val video get() = InstrumentationRegistry.getArguments().getString("video") ?: VIDEO
    private val ytdown get() = Python.getInstance().getModule("ytdown")
    private lateinit var motor: MotorJsDaWebView

    @Before
    fun preparar() {
        if (!Python.isStarted()) Python.start(AndroidPlatform(ctx))
        motor = MotorJsDaWebView(ctx)
        ytdown.callAttr("definir_motor_js", motor)
    }

    @Test
    fun envioDeScriptGrandePelaWebView() {
        // O tamanho do script que o yt-dlp monta (lib + core do ejs + player): 3,5 MB em 24/12/2026.
        val texto = "a".repeat(TAMANHO_DO_SCRIPT)
        val script = "var s = '$texto'; console.log(String(s.length));"
        val primeira = cronometrar { motor.avaliar(script) }
        val segunda = cronometrar { motor.avaliar(script) }
        Log.i(TAG, "envio de ${script.length / 1024} KB: ${primeira.second} ms (cria a WebView), ${segunda.second} ms (já criada)")
        assertEquals(TAMANHO_DO_SCRIPT.toString(), primeira.first)
        assertEquals(TAMANHO_DO_SCRIPT.toString(), segunda.first)
    }

    @Test
    fun desafioDeVerdadeNaWebView() {
        val r = medir("webview")
        assertTrue("a WebView não resolveu nenhum desafio: $r", r.optJSONArray("desafios_ms")?.length() ?: 0 > 0)
        assertTrue("extract_info sem áudio: $r", r.optBoolean("success"))
    }

    @Test
    fun desafioDeVerdadeNoQuickJs() {
        val r = medir("quickjs")
        assertTrue("o QuickJS não resolveu nenhum desafio: $r", r.optJSONArray("desafios_ms")?.length() ?: 0 > 0)
    }

    @Test
    fun clientesDeNavegadorComOPoToken() = runBlocking {
        val credencial = PoTokenPelaWebView(ctx).obter(video)
        Log.i(TAG, "credencial: ${credencial ?: "nenhuma (ver tag PoToken)"}")
        if (credencial == null) return@runBlocking
        val r = medir("webview", credencial.paraJson(), clientesDeNavegador = true)
        // Informativo: o status de cada cliente (mweb com token) sai no logcat do Python.
        Log.i(TAG, "com credencial e mweb: sucesso=${r.optBoolean("success")}")
    }

    private fun medir(motorJs: String, credencialJson: String? = null, clientesDeNavegador: Boolean = false): JSONObject {
        val json = ytdown.callAttr(
            "medir_motor_js",
            video,
            motorJs,
            ctx.applicationInfo.nativeLibraryDir,
            ctx.filesDir.absolutePath,
            credencialJson,
            clientesDeNavegador,
        ).toString()
        Log.i(TAG, "$motorJs: $json")
        return JSONObject(json)
    }

    private fun <T> cronometrar(bloco: () -> T): Pair<T, Long> {
        val inicio = System.nanoTime()
        val r = bloco()
        return r to (System.nanoTime() - inicio) / 1_000_000
    }

    private companion object {
        const val TAG = "MotorJsNoAparelho"
        const val VIDEO = "Bdxs0g2HEmQ"
        const val TAMANHO_DO_SCRIPT = 3_500_000
    }
}
