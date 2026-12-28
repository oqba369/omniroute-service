package com.freebuff.terminal

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import android.widget.FrameLayout
import android.view.View
import android.view.ViewGroup
import androidx.annotation.NonNull
import androidx.annotation.Nullable
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject

class ChatActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var terminalView: TerminalView
    private val sessions = mutableMapOf<String, TerminalSession>()
    private var activeId = "default"
    private var loginPendingSessionId: String? = null
    private val executor = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("freebuff_chats", MODE_PRIVATE) }
    private var setup: RuntimeSetup.Setup? = null
    private lateinit var connectivityManager: ConnectivityManager
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var loginPending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(16, 18, 23)
        window.navigationBarColor = Color.rgb(16, 18, 23)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        web = WebView(this).apply {
            setBackgroundColor(Color.rgb(16,18,23))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    publishNetworkState()
                }
                override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                    return !url.startsWith("file:///android_asset/")
                }
            }
            addJavascriptInterface(Bridge(), "Android")
        }
        terminalView = TerminalView(this, null).apply { visibility = View.INVISIBLE; setTextSize(12) }
        val frame = FrameLayout(this)
        frame.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(terminalView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(frame)
        web.loadUrl("file:///android_asset/chat.html")
        registerNetworkMonitor()
        executor.execute {
            try {
                setup = RuntimeSetup.prepare(applicationContext)
                runOnUiThread { emit("status", "Freebuff runtime ready") }
            } catch (e: Exception) {
                runOnUiThread { emit("error", "Runtime setup failed: " + (e.message ?: "unknown error")) }
            }
        }
    }


    private fun hasValidatedInternet(): Boolean {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun publishNetworkState() {
        val online = hasValidatedInternet()
        web.post {
            web.evaluateJavascript("window.setInternetStatus && window.setInternetStatus(" + online + ")", null)
        }
    }

    private fun registerNetworkMonitor() {
        connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { publishNetworkState() }
            override fun onLost(network: Network) { publishNetworkState() }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { publishNetworkState() }
        }
        networkCallback = callback
        try { connectivityManager.registerDefaultNetworkCallback(callback) } catch (_: Exception) { }
        publishNetworkState()
    }

    private fun emit(type: String, value: String) {
        val json = JSONObject.quote(value)
        web.evaluateJavascript("window.onNativeEvent && window.onNativeEvent("+JSONObject.quote(type)+","+json+")", null)
    }

    private fun startFreebuff(id: String, login: Boolean = false) {
        if (!id.matches(Regex("[A-Za-z0-9_-]{1,80}"))) {
            emit("error", "Invalid chat session identifier")
            return
        }
        activeId = id
        val existing = sessions[id]
        if (existing != null && !login) {
            terminalView.attachSession(existing)
            terminalView.updateSize()
            emit("status", "Reconnected to this chat's Freebuff process")
            return
        }
        val s = setup ?: run { emit("error", "Freebuff is still preparing"); return }
        if (login) existing?.finishIfRunning()
        loginPendingSessionId = if (login) id else null
        val binDir = java.io.File(filesDir, "bin").apply { mkdirs() }
        val launcher = java.io.File(binDir, "xdg-open")
        launcher.writeText("#!/system/bin/sh\ncase \"\$1\" in http://*|https://*) exec /system/bin/am start -a android.intent.action.VIEW -d \"\$1\";; esac\n")
        launcher.setExecutable(true, false)
        val args = arrayOf(s.loaderPath, "--library-path", s.libDir, s.binPath) + if (login) arrayOf("login") else emptyArray()
        val sessionHome = java.io.File(filesDir, "sessions/"+id+"/home").apply { mkdirs() }
        val env = arrayOf(
            "HOME="+sessionHome.absolutePath, "TERM=xterm-256color",
            "PATH="+binDir.absolutePath+":"+s.binDir+":"+s.libDir+":/system/bin:/system/xbin",
            "LD_LIBRARY_PATH="+s.libDir, "TMPDIR="+s.tmpDir,
            "CODEBUFF_RG_PATH="+(s.rgPath ?: ""), "CODEBUFF_WASM_DIR="+s.binDir,
            "CODEBUFF_IS_BINARY=true", "FREEBUFF_MODE=true"
        )
        val newSession = TerminalSession(s.loaderPath, sessionHome.absolutePath, args, env, 5000, Client(id))
        sessions[id] = newSession
        terminalView.attachSession(newSession)
        terminalView.updateSize()
        emit("status", if (login) "Starting browser sign-in…" else "Freebuff session started")
    }

    private inner class Client(private val chatId: String) : TerminalSessionClient {
        override fun onTextChanged(@NonNull changedSession: TerminalSession) {
            val txt = try { changedSession.getEmulator()?.getScreen()?.getTranscriptTextWithFullLinesJoined() ?: "" } catch (_: Exception) { "" }
            val safe = JSONObject.quote(txt.takeLast(12000))
            if (chatId == activeId) runOnUiThread { web.evaluateJavascript("window.onTerminalOutput && window.onTerminalOutput($safe)", null) }
            if (loginPendingSessionId == chatId) {
                val clean = txt.replace(Regex("\\u001B\\[[;\\d]*[ -/]*[@-~]"), "")
                val url = Regex("https://[^\\s\\u0000]+").find(clean)?.value
                    ?.trimEnd('.', ',', ';', ')', ']', '}', '>', '"', '\\'')
                if (!url.isNullOrBlank()) {
                    loginPendingSessionId = null
                    runOnUiThread {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            emit("status", "Sign-in page opened. Complete login in your browser, then return here.")
                        } catch (_: Exception) { emit("error", "Could not open browser. Sign-in URL: "+url) }
                    }
                }
            }
        }
        override fun onTitleChanged(@NonNull changedSession: TerminalSession) {}
        override fun onSessionFinished(@NonNull finishedSession: TerminalSession) {
            val wasCurrent = sessions[chatId] === finishedSession
            if (wasCurrent) sessions.remove(chatId)
            if (wasCurrent && loginPendingSessionId == chatId) loginPendingSessionId = null
            if (chatId == activeId) runOnUiThread { emit("status", "Freebuff process ended (exit "+finishedSession.exitStatus+"). Start agent to continue.") }
        }
        override fun onCopyTextToClipboard(@NonNull session: TerminalSession, text: String) {}
        override fun onPasteTextFromClipboard(@Nullable session: TerminalSession?) {}
        override fun onBell(@NonNull session: TerminalSession) {}
        override fun onColorsChanged(@NonNull session: TerminalSession) {}
        override fun onTerminalCursorStateChange(state: Boolean) {}
        override fun setTerminalShellPid(@NonNull session: TerminalSession, pid: Int) {}
        override fun getTerminalCursorStyle(): Int? = null
        override fun logError(tag: String, message: String) {}
        override fun logWarn(tag: String, message: String) {}
        override fun logInfo(tag: String, message: String) {}
        override fun logDebug(tag: String, message: String) {}
        override fun logVerbose(tag: String, message: String) {}
        override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {}
        override fun logStackTrace(tag: String, e: Exception) {}
    }

    private inner class Bridge {
        @JavascriptInterface fun login(id: String) { runOnUiThread { startFreebuff(id, true) } }
        @JavascriptInterface fun newSession(id: String) { runOnUiThread { startFreebuff(id, false) } }
        @JavascriptInterface fun send(id: String, text: String) {
            val s = sessions[id]
            if (s == null) { runOnUiThread { emit("error", "Start a Freebuff session first") }; return }
            val bytes = (text + "\n").toByteArray(StandardCharsets.UTF_8)
            s.write(bytes, 0, bytes.size)
            runOnUiThread { emit("status", "Message sent to Freebuff") }
        }
        @JavascriptInterface fun openTerminal() {
            runOnUiThread { startActivity(Intent(this@ChatActivity, MainActivity::class.java)) }
        }
        @JavascriptInterface fun shell(command: String, root: Boolean) {
            runOnUiThread {
                AlertDialog.Builder(this@ChatActivity)
                    .setTitle(if (root) "Run as root?" else "Run shell command?")
                    .setMessage(command)
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Run") { _, _ ->
                        executor.execute {
                            try {
                                val p = if (root) {
                                    val su = listOf("/system/bin/su","/system/xbin/su","/sbin/su").firstOrNull { java.io.File(it).canExecute() }
                                        ?: throw IllegalStateException("Magisk su not found")
                                    ProcessBuilder(su, "-c", command)
                                } else ProcessBuilder("/system/bin/sh", "-c", command)
                                p.redirectErrorStream(true)
                                val process = p.start()
                                val output = StringBuilder()
                                val reader = Thread {
                                    BufferedReader(InputStreamReader(process.inputStream)).use { r ->
                                        while (true) {
                                            val line = r.readLine() ?: break
                                            synchronized(output) { if (output.length < 16000) output.append(line).append('\n') }
                                        }
                                    }
                                }.apply { isDaemon = true; start() }
                                if (!process.waitFor(60, TimeUnit.SECONDS)) {
                                    process.destroyForcibly()
                                    reader.join(1500)
                                    throw IllegalStateException("Command timed out")
                                }
                                reader.join(1500)
                                val result = synchronized(output) { (output.toString()+"\n[exit "+process.exitValue()+"]").take(16000) }
                                runOnUiThread { emit("shell", result) }
                            } catch(e: Exception) { runOnUiThread { emit("error", e.message ?: "Shell failed") } }
                        }
                    }.show()
            }
        }
        @JavascriptInterface fun history(): String = prefs.getString("history", "[]") ?: "[]"
        @JavascriptInterface fun saveHistory(value: String) { prefs.edit().putString("history", value.take(100000)).apply() }
    }

    override fun onDestroy() {
        sessions.values.forEach { it.finishIfRunning() }
        sessions.clear()
        try { networkCallback?.let { connectivityManager.unregisterNetworkCallback(it) } } catch (_: Exception) { }
        executor.shutdownNow()
        web.destroy()
        super.onDestroy()
    }
}
