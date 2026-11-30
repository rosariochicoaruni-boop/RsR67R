package mz.caderneta.gastos

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader
import java.io.File

/**
 * Abre a Caderneta (pasta docs/ do repositório, empacotada como assets).
 * Os dados ficam no armazenamento do WebView, dentro do próprio app,
 * e continuam lá quando se instala uma versão nova por cima.
 */
class MainActivity : Activity() {

    private lateinit var web: WebView
    private var topInsetCss = 0f

    private fun sendInsets() {
        if (::web.isInitialized) {
            web.evaluateJavascript("window.__cadernetaInsets && window.__cadernetaInsets($topInsetCss)", null)
        }
    }
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    private val assetLoader by lazy {
        WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Ecrã inteiro (obrigatório no Android 15): o conteúdo recebe margens das barras do sistema.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val bg = getColor(R.color.fundo)

        val root = FrameLayout(this).apply { setBackgroundColor(bg) }
        web = WebView(this).apply { setBackgroundColor(bg) }
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)

        // Tema escuro: ícones claros nas barras do sistema.
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        // O céu azul do topo passa por baixo da barra de estado: a altura dela vai para o CSS.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, 0, bars.right, maxOf(bars.bottom, ime.bottom))
            topInsetCss = bars.top / resources.displayMetrics.density
            sendInsets()
            WindowInsetsCompat.CONSUMED
        }

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            userAgentString = "$userAgentString CadernetaApp/${BuildConfigInfo.VERSION}"
        }
        web.addJavascriptInterface(Ponte(), "CadernetaAndroid")

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                assetLoader.shouldInterceptRequest(request.url)

            override fun onPageFinished(view: WebView, url: String) {
                sendInsets()
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == HOST) return false
                // Links externos abrem no navegador.
                try { startActivity(Intent(Intent.ACTION_VIEW, request.url)) } catch (e: ActivityNotFoundException) { }
                return true
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            // "Restaurar cópia": escolher o ficheiro .json no telemóvel.
            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams,
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                val pick = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                return try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent.createChooser(pick, "Escolher a cópia de segurança"), PEDIDO_FICHEIRO)
                    true
                } catch (e: ActivityNotFoundException) {
                    fileCallback = null
                    false
                }
            }
        }

        if (savedInstanceState == null || web.restoreState(savedInstanceState) == null) {
            web.loadUrl("https://$HOST/assets/index.html#lancar")
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == PEDIDO_FICHEIRO) {
            val uri = data?.data
            fileCallback?.onReceiveValue(if (resultCode == RESULT_OK && uri != null) arrayOf(uri) else null)
            fileCallback = null
            return
        }
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
    }

    // Botão "voltar": fecha a janela aberta ou volta a Lançar; em Lançar, sai do app.
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("(window.__cadernetaVoltar && window.__cadernetaVoltar()) ? 'sim' : 'nao'") { r ->
            if (r?.contains("sim") != true) finish()
        }
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    /** Chamado pelo JavaScript para partilhar a cópia de segurança e o ficheiro do Excel. */
    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == PEDIDO_SMS) {
            val ok = grantResults.isNotEmpty() && grantResults.all { it == android.content.pm.PackageManager.PERMISSION_GRANTED }
            if (!ok) SmsLeitor.definir(this, false)
            web.evaluateJavascript("window.__cadernetaPermissaoSms && window.__cadernetaPermissaoSms($ok)", null)
            // também pedir notificações, para o aviso de novo movimento
            if (ok && !notificacoesPermitidas()) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), PEDIDO_NOTIFICACOES)
            return
        }
        if (requestCode == PEDIDO_NOTIFICACOES) {
            val ok = grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!ok) Lembretes.definir(this, false, Lembretes.hora(this), Lembretes.minuto(this))
            web.evaluateJavascript("window.__cadernetaPermissao && window.__cadernetaPermissao($ok)", null)
            return
        }
        @Suppress("DEPRECATION")
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    private fun notificacoesPermitidas(): Boolean =
        android.os.Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun smsPermitido(): Boolean =
        checkSelfPermission(android.Manifest.permission.RECEIVE_SMS) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(android.Manifest.permission.READ_SMS) == android.content.pm.PackageManager.PERMISSION_GRANTED

    inner class Ponte {
        @JavascriptInterface
        fun definirLembrete(ativo: Boolean, hora: Int, minuto: Int) {
            Lembretes.definir(this@MainActivity, ativo, hora, minuto)
            if (ativo && !notificacoesPermitidas()) {
                runOnUiThread { requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), PEDIDO_NOTIFICACOES) }
            }
        }

        @JavascriptInterface
        fun estadoLembrete(): String {
            val c = this@MainActivity
            return "{\"ativo\":${Lembretes.ativo(c)},\"hora\":${Lembretes.hora(c)},\"minuto\":${Lembretes.minuto(c)},\"permitido\":${notificacoesPermitidas()}}"
        }

        @JavascriptInterface
        fun definirSms(ativo: Boolean) {
            SmsLeitor.definir(this@MainActivity, ativo)
            if (ativo && !smsPermitido()) {
                runOnUiThread {
                    requestPermissions(arrayOf(android.Manifest.permission.RECEIVE_SMS, android.Manifest.permission.READ_SMS), PEDIDO_SMS)
                }
            }
        }

        @JavascriptInterface
        fun estadoSms(): String =
            "{\"ativo\":${SmsLeitor.ativo(this@MainActivity)},\"permitido\":${smsPermitido()},\"aviso\":${SmsLeitor.aviso(this@MainActivity)}}"

        @JavascriptInterface
        fun definirSmsAviso(on: Boolean) = SmsLeitor.definirAviso(this@MainActivity, on)

        /** Layout escolhido: cor dos ícones das barras do sistema e fundo por trás da barra de navegação. */
        @JavascriptInterface
        fun barras(iconesEscuros: Boolean, cor: String) {
            runOnUiThread {
                val root = web.parent as? android.view.View ?: return@runOnUiThread
                try { root.setBackgroundColor(android.graphics.Color.parseColor(cor)) } catch (e: IllegalArgumentException) { }
                WindowCompat.getInsetsController(window, root).apply {
                    isAppearanceLightStatusBars = iconesEscuros
                    isAppearanceLightNavigationBars = iconesEscuros
                }
            }
        }

        /** Como barras(), mas com cor dos ícones separada para a barra de estado e a de navegação. */
        @JavascriptInterface
        fun barras2(estadoEscuros: Boolean, navEscuros: Boolean, cor: String) {
            runOnUiThread {
                val root = web.parent as? android.view.View ?: return@runOnUiThread
                try { root.setBackgroundColor(android.graphics.Color.parseColor(cor)) } catch (e: IllegalArgumentException) { }
                WindowCompat.getInsetsController(window, root).apply {
                    isAppearanceLightStatusBars = estadoEscuros
                    isAppearanceLightNavigationBars = navEscuros
                }
            }
        }

        /**
         * Envia um pedido JSON ao servidor do LAF financeiro (api.php). Só https.
         * A resposta volta ao JavaScript por window.__lafResposta(id, estado, texto).
         */
        @JavascriptInterface
        fun lafPedido(url: String, corpo: String, id: String) {
            Thread {
                var estado = 0
                var texto = ""
                try {
                    val u = java.net.URL(url)
                    if (u.protocol != "https") throw IllegalArgumentException("Só https")
                    val c = u.openConnection() as java.net.HttpURLConnection
                    c.requestMethod = "POST"
                    c.connectTimeout = 15000
                    c.readTimeout = 25000
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    c.setRequestProperty("Accept", "application/json")
                    c.outputStream.use { it.write(corpo.toByteArray(Charsets.UTF_8)) }
                    estado = c.responseCode
                    val s = if (estado in 200..299) c.inputStream else (c.errorStream ?: c.inputStream)
                    texto = s.bufferedReader(Charsets.UTF_8).use { it.readText() }.take(20_000_000)
                    c.disconnect()
                } catch (e: Exception) {
                    estado = 0
                    texto = ""
                }
                val js = "window.__lafResposta && window.__lafResposta(" + org.json.JSONObject.quote(id) + "," + estado + "," +
                    org.json.JSONObject.quote(texto) + ")"
                runOnUiThread { if (::web.isInitialized) web.evaluateJavascript(js, null) }
            }.start()
        }

        /** Com código ativo: esconde o conteúdo na lista de apps recentes e impede capturas de ecrã. */
        @JavascriptInterface
        fun proteger(on: Boolean) {
            runOnUiThread {
                if (on) window.setFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE, android.view.WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
        }

        @JavascriptInterface
        fun smsPendentes(): String = SmsLeitor.pendentes(this@MainActivity)

        @JavascriptInterface
        fun smsLimpar() = SmsLeitor.limpar(this@MainActivity)

        /** Lê e esvazia a fila de SMS recebidas, de uma só vez. */
        @JavascriptInterface
        fun smsTirar(): String = SmsLeitor.tirar(this@MainActivity)

        /** SMS da caixa de entrada depois de [desdeMs] (texto com o número em milissegundos). */
        @JavascriptInterface
        fun smsDesde(desdeMs: String): String =
            if (smsPermitido() && SmsLeitor.ativo(this@MainActivity)) SmsLeitor.desde(this@MainActivity, desdeMs.toDoubleOrNull()?.toLong() ?: 0L) else "[]"

        @JavascriptInterface
        fun lerSmsAntigas(dias: Int): String =
            if (smsPermitido()) SmsLeitor.antigas(this@MainActivity, dias) else "[]"

        @JavascriptInterface
        fun ultimoLancamento(dia: String) {
            Lembretes.registarUltimo(this@MainActivity, dia)
        }

        @JavascriptInterface
        fun partilharFicheiro(nome: String, tipo: String, conteudo: String) {
            runOnUiThread {
                try {
                    val pasta = File(cacheDir, "partilha").apply { mkdirs() }
                    val seguro = nome.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "caderneta.txt" }
                    val ficheiro = File(pasta, seguro).apply { writeText(conteudo, Charsets.UTF_8) }
                    val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.ficheiros", ficheiro)
                    val enviar = Intent(Intent.ACTION_SEND).apply {
                        type = tipo
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, seguro)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(enviar, "Guardar ou enviar $seguro"))
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Não foi possível criar o ficheiro.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private object BuildConfigInfo { const val VERSION = "1" }

    companion object {
        private const val HOST = "appassets.androidplatform.net"
        private const val PEDIDO_FICHEIRO = 41
        private const val PEDIDO_NOTIFICACOES = 42
        private const val PEDIDO_SMS = 43
    }
}
