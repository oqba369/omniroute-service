from pathlib import Path
import sys
root = Path(sys.argv[1])
main = root / "app/src/main/java/com/freebuff/terminal/MainActivity.kt"
gradle = root / "app/build.gradle.kts"
s = main.read_text()

def once(old, new, label):
    global s
    n = s.count(old)
    if n != 1:
        raise SystemExit(f"{label}: expected one match, found {n}")
    s = s.replace(old, new)

once("import android.app.Activity\nimport android.content.ActivityNotFoundException",
     "import android.app.Activity\nimport android.app.AlertDialog\nimport android.content.ActivityNotFoundException", "imports")
once("import android.os.Environment\n", "import android.os.Environment\nimport android.system.Os\n", "os import")
once("import android.widget.Toast\n\nclass MainActivity",
     "import android.widget.Toast\nimport java.io.File\nimport java.io.FileOutputStream\n\nclass MainActivity", "file imports")
once("private const val REQ_PICK_DIR = 1001\n    }",
     "private const val REQ_PICK_DIR = 1001\n        private const val REQ_IMPORT_RISH = 1002\n        private const val REQ_IMPORT_RISH_DEX = 1003\n    }", "request codes")
once('private var cwd: String = ""',
     'private var cwd: String = ""\n    private var executionMode: ExecutionMode = ExecutionMode.NORMAL\n    private lateinit var modeButton: TextView\n    private var loginFlowActive: Boolean = false', "mode fields")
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
        }""", "root")

start = s.index("    private fun prepareAndLaunch() {")
end = s.index("    // ---------------------------------------------------------------------\n    // Extra-keys bar", start)
new = """    private fun prepareAndLaunch(loginOnly: Boolean = false) {
        Toast.makeText(this, "Preparing Freebuff engine...", Toast.LENGTH_LONG).show()
        Thread {
            try {
                val setup = RuntimeSetup.prepare(applicationContext)
                val prepared = ExecutionModeSupport.prepare(this, setup, cwd, executionMode, loginOnly)
                runOnUiThread {
                    Toast.makeText(this, "Launching Freebuff (${executionMode.title})...", Toast.LENGTH_SHORT).show()
                    loginFlowActive = loginOnly
                    launchSession(prepared)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to prepare/launch Freebuff", e)
                runOnUiThread {
                    Toast.makeText(this, "Launch failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun launchSession(prepared: PreparedLaunch) {
        session?.finishIfRunning()
        val newSession = TerminalSession(
            prepared.executable, prepared.workingDirectory, prepared.arguments,
            prepared.environment, 5000, sessionClient,
        )
        session = newSession
        terminalView.attachSession(newSession)
        terminalView.updateSize()
        terminalView.setTerminalCursorBlinkerState(true, true)
        terminalView.requestFocus()
    }

"""
s = s[:start] + new + s[end:]

toolbar = """    private fun buildToolbar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#161B22"))
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        modeButton = toolbarButton("MODE: NORMAL") { showModePicker() }
        bar.addView(modeButton, LinearLayout.LayoutParams(0, dp(38), 1f))
        bar.addView(toolbarButton("SIGN IN") { restart(loginOnly = true) })
        return bar
    }

    private fun toolbarButton(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundDrawable(roundedBg(Color.parseColor("#21262D")))
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)
            ).apply { marginEnd = dp(6) }
        }

    private fun showModePicker() {
        val modes = ExecutionMode.values()
        AlertDialog.Builder(this)
            .setTitle("Freebuff execution mode")
            .setItems(modes.map { "${it.title} — ${it.detail}" }.toTypedArray()) { _, which ->
                chooseExecutionMode(modes[which])
            }
            .setNeutralButton("Import Shizuku files") { _, _ -> importShizukuFiles() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseExecutionMode(mode: ExecutionMode) {
        when (mode) {
            ExecutionMode.NORMAL -> setExecutionMode(mode)
            ExecutionMode.ROOT -> AlertDialog.Builder(this)
                .setTitle("Run Freebuff as root?")
                .setMessage("Freebuff and commands it launches will have full root access. They can change or delete system data. Use this only on your own device and review actions before approving them.")
                .setPositiveButton("Enable Root") { _, _ -> setExecutionMode(mode) }
                .setNegativeButton("Cancel", null).show()
            ExecutionMode.ADB -> AlertDialog.Builder(this)
                .setTitle("Run as Android shell?")
                .setMessage("This runs Freebuff as Android shell UID 2000 through Magisk. It has broader system permissions than a normal app, but it is not the same as a USB ADB connection.")
                .setPositiveButton("Use shell mode") { _, _ -> setExecutionMode(mode) }
                .setNegativeButton("Cancel", null).show()
            ExecutionMode.SHIZUKU -> {
                if (ExecutionModeSupport.hasRish(this)) setExecutionMode(mode)
                else AlertDialog.Builder(this)
                    .setTitle("Set up Shizuku")
                    .setMessage("In Shizuku, open “Use Shizuku in terminal apps” and export both files: rish and rish_shizuku.dex. Import them here; then start Shizuku and grant Freebuff permission.")
                    .setPositiveButton("Import files") { _, _ ->
                        executionMode = mode
                        modeButton.text = "MODE: SHIZUKU"
                        importShizukuFiles()
                    }
                    .setNegativeButton("Cancel", null).show()
            }
        }
    }

    private fun setExecutionMode(mode: ExecutionMode) {
        executionMode = mode
        modeButton.text = "MODE: ${mode.title.uppercase()}"
        restart()
    }

    private fun importShizukuFiles() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try { startActivityForResult(intent, REQ_IMPORT_RISH) }
        catch (e: ActivityNotFoundException) { showToast("No document picker is available.") }
    }

    private fun copyShizukuDocument(uri: Uri, target: File) {
        try {
            target.parentFile?.mkdirs()
            val input = contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Could not read selected file.")
            input.use { source -> FileOutputStream(target).use { destination -> source.copyTo(destination) } }
            showToast("Imported ${target.name}")
        } catch (e: Exception) {
            showToast("Import failed: ${e.message}")
            Log.e(TAG, "Shizuku file import failed", e)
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
        try { startActivityForResult(intent, REQ_PICK_DIR) }
        catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "File picker unavailable", Toast.LENGTH_SHORT).show()
        }
    }""", "folder picker")

start = s.index('    @Deprecated("Deprecated in Java")\n    override fun onActivityResult')
end = s.index("    /** Best-effort conversion of a SAF tree URI", start)
result_handler = """    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == REQ_IMPORT_RISH && resultCode == RESULT_OK && uri != null) {
            val rish = File(filesDir, "shizuku/rish")
            copyShizukuDocument(uri, rish)
            try { Os.chmod(rish.absolutePath, 0x1ED) } catch (_: Exception) {}
            val dexIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            }
            try { startActivityForResult(dexIntent, REQ_IMPORT_RISH_DEX) }
            catch (e: ActivityNotFoundException) { showToast("Could not open picker for rish_shizuku.dex") }
            return
        }
        if (requestCode == REQ_IMPORT_RISH_DEX && resultCode == RESULT_OK && uri != null) {
            val dex = File(filesDir, "shizuku/rish_shizuku.dex")
            copyShizukuDocument(uri, dex)
            try { Os.chmod(dex.absolutePath, 0x124) } catch (_: Exception) {}
            if (ExecutionModeSupport.hasRish(this)) {
                showToast("Shizuku files ready. Start Shizuku and grant Freebuff permission.")
                if (executionMode == ExecutionMode.SHIZUKU) restart()
            }
            return
        }
        if (requestCode == REQ_PICK_DIR && resultCode == RESULT_OK && uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: SecurityException) { }
            val path = uriToFileSystemPath(uri)
            if (path != null) {
                cwd = path
                Toast.makeText(this, "Working folder: $path", Toast.LENGTH_SHORT).show()
                prepareAndLaunch()
            } else Toast.makeText(this, "Could not resolve folder path", Toast.LENGTH_SHORT).show()
        }
    }

"""
s = s[:start] + result_handler + s[end:]
finished_handler = """
    internal fun onTerminalSessionFinished(exitCode: Int) {
        if (loginFlowActive && exitCode == 0) {
            loginFlowActive = false
            showToast("Sign-in complete. Opening Freebuff...")
            terminalView.postDelayed({ prepareAndLaunch() }, 800)
        } else {
            loginFlowActive = false
            showToast("Freebuff ended (exit " + exitCode + "). Tap restart to relaunch.")
        }
    }

"""
insert_handler = s.index("    fun getClipboardText()")
s = s[:insert_handler] + finished_handler + s[insert_handler:]
main.write_text(s)

client = root / "app/src/main/java/com/freebuff/terminal/FreebuffSessionClient.kt"
cs = client.read_text()
begin = cs.index("    override fun onSessionFinished")
finish = cs.index("\n    }", begin) + len("\n    }")
cs = cs[:begin] + """    override fun onSessionFinished(@NonNull finishedSession: TerminalSession) {
        activity.onTerminalSessionFinished(finishedSession.exitStatus)
    }""" + cs[finish:]
client.write_text(cs)

g = gradle.read_text()
if "versionCode = 1" not in g: raise SystemExit("Gradle versionCode anchor not found")
g = g.replace("versionCode = 1", "versionCode = 2").replace('versionName = "1.0"', 'versionName = "1.1"')
gradle.write_text(g)
print("Patched app UI, sign-in launcher, Shizuku import flow and version 1.1.")
