from pathlib import Path
import sys

root = Path(sys.argv[1])
main = root / "app/src/main/java/com/freebuff/terminal/MainActivity.kt"
client = root / "app/src/main/java/com/freebuff/terminal/FreebuffSessionClient.kt"
gradle = root / "app/build.gradle.kts"
s = main.read_text()

def once(old, new, label):
    global s
    count = s.count(old)
    if count != 1:
        raise SystemExit(label + ": expected one match, got " + str(count))
    s = s.replace(old, new)

once("import android.app.Activity\n",
     "import android.app.Activity\nimport android.app.AlertDialog\n", "activity import")
once("import android.os.Environment\n",
     "import android.os.Environment\nimport android.system.Os\n", "system import")
once("import android.widget.LinearLayout\n",
     "import android.widget.LinearLayout\nimport android.widget.ScrollView\n", "view import")
once("import android.widget.Toast\n",
     "import android.widget.Toast\nimport java.io.File\nimport java.io.FileOutputStream\n", "file imports")
once("private const val REQ_PICK_DIR = 1001\n    }",
     "private const val REQ_PICK_DIR = 1001\n"
     "        private const val REQ_IMPORT_RISH = 1002\n"
     "        private const val REQ_IMPORT_RISH_DEX = 1003\n"
     "    }", "request codes")
once('private var cwd: String = ""',
     'private var cwd: String = ""\n'
     "    private var deviceToolsMode: ExecutionMode = ExecutionMode.NORMAL\n"
     "    private lateinit var modeButton: TextView\n"
     "    private var loginFlowActive: Boolean = false\n"
     "    private var loginBrowserLaunched: Boolean = false\n"
     "    private var pendingLoginUrl: String? = null", "activity state")

once("""        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D1117"))
            addView(terminalFrame, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(buildExtraKeysBar(), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }""",
"""        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D1117"))
            addView(buildToolbar(), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(terminalFrame, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(buildExtraKeysBar(), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }""", "root layout")

start = s.index("    private fun prepareAndLaunch() {")
end = s.index("    // ---------------------------------------------------------------------\n    // Extra-keys bar", start)
launch_code = """    private fun prepareAndLaunch(loginOnly: Boolean = false) {
        if (loginOnly) {\n            loginFlowActive = true\n            loginBrowserLaunched = false\n            pendingLoginUrl = null\n        }
        Toast.makeText(this, "Preparing Freebuff engine...", Toast.LENGTH_LONG).show()
        Thread {
            try {
                val setup = RuntimeSetup.prepare(applicationContext)
                installBrowserLauncher()
                runOnUiThread { launchSession(setup, loginOnly) }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to prepare Freebuff runtime", e)
                runOnUiThread {
                    loginFlowActive = false
                    Toast.makeText(this, "Setup failed: " + e.message, Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun installBrowserLauncher() {
        val bin = File(filesDir, "bin").apply { mkdirs() }
        val launcher = File(bin, "xdg-open")
        launcher.writeText(
            "#!/system/bin/sh\\n" +
            "URL=\\\"\$1\\\"\\n" +
            "case \\\"\$URL\\\" in http://*|https://*) ;; *) exit 2 ;; esac\\n" +
            "exec /system/bin/am start -a android.intent.action.VIEW -d \\\"\$URL\\\"\\n"
        )
        Os.chmod(launcher.absolutePath, 0x1ED)
    }

    private fun launchSession(setup: RuntimeSetup.Setup, loginOnly: Boolean) {
        session?.finishIfRunning()
        val args = if (loginOnly) {
            arrayOf(setup.loaderPath, "--library-path", setup.libDir, setup.binPath, "login")
        } else {
            arrayOf(setup.loaderPath, "--library-path", setup.libDir, setup.binPath)
        }
        val appBin = File(filesDir, "bin").absolutePath
        val env = buildList {
            add("HOME=" + setup.homeDir)
            add("TERM=xterm-256color")
            add("PATH=" + appBin + ":" + setup.binDir + ":" + setup.libDir + ":/system/bin:/system/xbin")
            add("LD_LIBRARY_PATH=" + setup.libDir)
            add("TMPDIR=" + setup.tmpDir)
            if (setup.rgPath != null) add("CODEBUFF_RG_PATH=" + setup.rgPath)
            add("CODEBUFF_WASM_DIR=" + setup.binDir)
            add("CODEBUFF_IS_BINARY=true")
            add("FREEBUFF_MODE=true")
        }.toTypedArray()

        val newSession = TerminalSession(
            setup.loaderPath, cwd, args, env, 5000, sessionClient,
        )
        session = newSession
        terminalView.attachSession(newSession)
        terminalView.updateSize()
        terminalView.setTerminalCursorBlinkerState(true, true)
        terminalView.requestFocus()
        showToast(if (loginOnly) "Starting Freebuff sign-in in your browser..." else "Freebuff ready.")
    }

"""
s = s[:start] + launch_code + s[end:]

toolbar = """    private fun buildToolbar(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#161B22"))
            setPadding(dp(8), dp(5), dp(8), dp(5))
        }
        modeButton = toolbarButton("TOOLS: NORMAL") { showModePicker() }
        row.addView(modeButton)
        row.addView(toolbarButton("SIGN IN") { restart(loginOnly = true) })
        row.addView(toolbarButton("DEVICE CHECKS") { showDiagnostics() })
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun toolbarButton(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            setBackgroundDrawable(roundedBg(Color.parseColor("#21262D")))
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)
            ).apply { marginEnd = dp(6) }
        }

    private fun showModePicker() {
        val modes = ExecutionMode.values()
        AlertDialog.Builder(this)
            .setTitle("Device diagnostics permission")
            .setItems(modes.map { it.title + " — " + it.detail }.toTypedArray()) { _, which ->
                deviceToolsMode = modes[which]
                modeButton.text = "TOOLS: " + deviceToolsMode.title.uppercase()
                showToast(deviceToolsMode.title + " selected for Device Checks. Freebuff itself stays in app mode.")
            }
            .setNeutralButton("Import Shizuku files") { _, _ -> importShizukuFiles() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showDiagnostics() {
        val checks = DeviceDiagnostic.values()
        AlertDialog.Builder(this)
            .setTitle("Device checks · " + deviceToolsMode.title)
            .setItems(checks.map { it.title }.toTypedArray()) { _, which ->
                confirmDiagnostic(checks[which])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDiagnostic(check: DeviceDiagnostic) {
        val command = check.argv.joinToString(" ")
        AlertDialog.Builder(this)
            .setTitle(check.title)
            .setMessage("Permission mode: " + deviceToolsMode.title + "\\nRead-only command:\\n" + command + "\\n\\nRun this command on this phone?")
            .setPositiveButton("Run") { _, _ -> runDiagnostic(check) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runDiagnostic(check: DeviceDiagnostic) {
        showToast("Running " + check.title + "...")
        Thread {
            val result = try {
                ExecutionModeSupport.run(this, deviceToolsMode, check)
            } catch (e: Exception) {
                "Not available: " + (e.message ?: e.javaClass.simpleName)
            }
            runOnUiThread { showDiagnosticResult(check.title, result) }
        }.start()
    }

    private fun showDiagnosticResult(title: String, result: String) {
        val output = TextView(this).apply {
            text = result
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.WHITE)
            setTextIsSelectable(true)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val scroll = ScrollView(this).apply {
            addView(output)
            setBackgroundColor(Color.parseColor("#0D1117"))
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun importShizukuFiles() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try { startActivityForResult(intent, REQ_IMPORT_RISH) }
        catch (e: ActivityNotFoundException) { showToast("No document picker is available.") }
    }

    private fun copyShizukuFile(uri: Uri, target: File) {
        target.parentFile?.mkdirs()
        val input = contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Could not open selected file.")
        input.use { source ->
            FileOutputStream(target).use { destination -> source.copyTo(destination) }
        }
    }

    internal fun inspectLoginOutput(changedSession: TerminalSession) {
        if (!loginFlowActive || loginBrowserLaunched) return
        val transcript = try {
            changedSession.getEmulator()?.getScreen()?.getTranscriptTextWithFullLinesJoined() ?: ""
        } catch (_: Exception) { "" }
        val url = transcript.split(Regex("\\\\s+"))
            .firstOrNull { it.startsWith("https://freebuff.com/login?") }
            ?.trimEnd('.', ',', ')', ']', '>')
        if (url.isNullOrBlank()) return
        loginBrowserLaunched = true
        pendingLoginUrl = url
        runOnUiThread {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (e: ActivityNotFoundException) {
                setClipboardText(url)
                showToast("Browser unavailable. Sign-in URL copied to clipboard.")
            }
        }
    }

"""
insert = s.index("    private fun buildExtraKeysBar()")
s = s[:insert] + toolbar + s[insert:]

once("""    private fun restart() {
        session?.finishIfRunning()
        prepareAndLaunch()
    }""",
"""    private fun restart(loginOnly: Boolean = false) {
        session?.finishIfRunning()
        prepareAndLaunch(loginOnly)
    }""", "restart")

once("""    private fun pickWorkingFolder() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            try {
                startActivityForResult(intent, REQ_PICK_DIR)
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, "File picker unavailable", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(this, "Folder picker requires Android 10+", Toast.LENGTH_SHORT).show()
        }
    }""",
"""    private fun pickWorkingFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        try {
            startActivityForResult(intent, REQ_PICK_DIR)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "File picker unavailable", Toast.LENGTH_SHORT).show()
        }
    }""", "folder picker")

start = s.index('    @Deprecated("Deprecated in Java")\n    override fun onActivityResult')
end = s.index("    /** Best-effort conversion of a SAF tree URI", start)
handler = """    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == REQ_IMPORT_RISH && resultCode == RESULT_OK && uri != null) {
            try {
                val rish = File(filesDir, "shizuku/rish")
                copyShizukuFile(uri, rish)
                rish.setExecutable(true, false)
                val dexPicker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivityForResult(dexPicker, REQ_IMPORT_RISH_DEX)
            } catch (e: Exception) {
                showToast("Could not import rish: " + e.message)
            }
            return
        }
        if (requestCode == REQ_IMPORT_RISH_DEX && resultCode == RESULT_OK && uri != null) {
            try {
                val dex = File(filesDir, "shizuku/rish_shizuku.dex")
                copyShizukuFile(uri, dex)
                dex.setReadable(true, true)
                if (ExecutionModeSupport.hasRish(this)) {
                    showToast("Shizuku files imported. Start Shizuku and grant Freebuff access.")
                }
            } catch (e: Exception) {
                showToast("Could not import Shizuku DEX: " + e.message)
            }
            return
        }
        if (requestCode == REQ_PICK_DIR && resultCode == RESULT_OK && uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (_: SecurityException) { }
            val path = uriToFileSystemPath(uri)
            if (path != null) {
                cwd = path
                Toast.makeText(this, "Working folder: " + path, Toast.LENGTH_SHORT).show()
                prepareAndLaunch()
            } else {
                Toast.makeText(this, "Could not resolve folder path", Toast.LENGTH_SHORT).show()
            }
        }
    }

"""
s = s[:start] + handler + s[end:]
main.write_text(s)

cs = client.read_text()
text_start = cs.index("    override fun onTextChanged")
text_end = cs.index("\n    }", text_start) + len("\n    }")
cs = cs[:text_start] + """    override fun onTextChanged(@NonNull changedSession: TerminalSession) {
        activity.terminalView.onScreenUpdated()
        activity.inspectLoginOutput(changedSession)
    }""" + cs[text_end:]
begin = cs.index("    override fun onSessionFinished")
finish = cs.index("\n    }", begin) + len("\n    }")
cs = cs[:begin] + """    override fun onSessionFinished(@NonNull finishedSession: TerminalSession) {
        activity.onTerminalSessionFinished(finishedSession.exitStatus)
    }""" + cs[finish:]
client.write_text(cs)

finished_handler = """
    internal fun onTerminalSessionFinished(exitCode: Int) {
        if (loginFlowActive) {
            loginFlowActive = false
            if (exitCode == 0) {
                showToast("Freebuff sign-in completed. Starting your chat...")
                terminalView.postDelayed({ prepareAndLaunch(false) }, 700)
            } else {
                showToast("Sign-in did not complete (exit " + exitCode + "). Tap SIGN IN to retry.")
            }
        } else {
            showToast("Freebuff ended (exit " + exitCode + "). Tap restart to relaunch.")
        }
    }

"""
insert_handler = s.index("    fun getClipboardText()")
s = s[:insert_handler] + finished_handler + s[insert_handler:]
main.write_text(s)

g = gradle.read_text()
if "versionCode = 1" not in g:
    raise SystemExit("expected clean upstream versionCode anchor not found")
g = g.replace("versionCode = 1", "versionCode = 3")
g = g.replace('versionName = "1.0"', 'versionName = "1.2"')
gradle.write_text(g)

print("Applied Freebuff login flow, toolbar and four device diagnostic modes.")


# Install the ChatGPT-style WebView shell as the launcher while keeping the
# upstream terminal activity available from the chat UI.
manifest = root / "app/src/main/AndroidManifest.xml"
m = manifest.read_text()
if 'android:name=".ChatActivity"' not in m:
    m = m.replace(
        '<activity\\n            android:name=".MainActivity"',
        '<activity android:name=".ChatActivity" android:exported="true" />\\n\\n        <activity\\n            android:name=".MainActivity"'
    )
    m = m.replace('android:name="android.intent.action.MAIN"','android:name="android.intent.action.MAIN"',1)
    m = m.replace('android:name=".MainActivity"','android:name=".MainActivity"',1)
    # Move the launcher filter from MainActivity to ChatActivity.
    old = '''        <activity
            android:name=".MainActivity"
            android:exported="true"
            android:configChanges="orientation|screenSize|keyboardHidden|screenLayout|smallestScreenSize"
            android:launchMode="singleTask">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>'''
    new = '''        <activity android:name=".ChatActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
        <activity
            android:name=".MainActivity"
            android:exported="true"
            android:configChanges="orientation|screenSize|keyboardHidden|screenLayout|smallestScreenSize"
            android:launchMode="singleTask" />'''
    if old not in m:
        raise SystemExit("Launcher activity manifest anchor not found")
    manifest.write_text(m.replace(old, new))
print("Installed Freebuff Chat launcher.")
