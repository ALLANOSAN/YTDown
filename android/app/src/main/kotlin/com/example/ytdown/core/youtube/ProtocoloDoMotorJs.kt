package com.example.ytdown.core.youtube

import com.google.gson.JsonParser

/**
 * O que vai e volta pelo `evaluateJavascript` do [MotorJsDaWebView]. Puro: testado na JVM (e no V8 do
 * node, quando há node no computador).
 *
 * O yt-dlp monta o script para deno/node/quickjs: lib + core do yt-dlp-ejs, o player (~2-3 MB) e um
 * `console.log(JSON.stringify(resultado))` no fim; espera de volta o texto impresso. Aqui o script roda
 * dentro de uma função com um `console` próprio, que guarda o que seria impresso: nada vaza para o
 * escopo global (cada avaliação começa limpa) e o valor da expressão é um JSON
 * `{"ok":true,"saida":...}` ou `{"ok":false,"erro":...}`, que o `evaluateJavascript` entrega já
 * serializado como string JSON.
 *
 * Por que o script inteiro de uma vez, sem a página puxar pedaços por uma `@JavascriptInterface`: o
 * `evaluateJavascript` não tem limite de tamanho documentado (o de 2 MB é do `loadUrl("javascript:")`),
 * e o pedaço por interface passa pelo mesmo IPC do Chromium, só que em N viagens síncronas. O
 * MotorJsNoAparelhoTest mede o envio de 3,5 MB no aparelho.
 */
object ProtocoloDoMotorJs {

    fun embrulhar(script: String): String = buildString(script.length + 600) {
        append("(function () {\n")
        append("  var ytdownSaida = [];\n")
        append("  function ytdownGuardar() { ytdownSaida.push(Array.prototype.map.call(arguments, String).join(' ')); }\n")
        append("  var console = { log: ytdownGuardar, info: function () {}, warn: function () {}, error: function () {}, debug: function () {} };\n")
        append("  try {\n")
        append("    (function () {\n")
        append(script)
        append("\n    })();\n")
        append("    return JSON.stringify({ ok: true, saida: ytdownSaida.join('\\n') });\n")
        append("  } catch (e) {\n")
        append("    return JSON.stringify({ ok: false, erro: String((e && e.stack) || e) });\n")
        append("  }\n")
        append("})()")
    }

    /** [valor]: o que o callback do `evaluateJavascript` recebeu. Sucesso = o texto do console.log. */
    fun ler(valor: String?): Result<String> = runCatching {
        val texto = JsonParser.parseString(valor ?: "null")
        require(texto.isJsonPrimitive && texto.asJsonPrimitive.isString) { "WebView sem resultado (${valor?.take(40)})" }
        val resposta = JsonParser.parseString(texto.asString).asJsonObject
        if (resposta.get("ok")?.asBoolean == true) {
            resposta.get("saida").asString
        } else {
            throw IllegalStateException("JS: ${resposta.get("erro")?.asString?.take(300)}")
        }
    }
}
