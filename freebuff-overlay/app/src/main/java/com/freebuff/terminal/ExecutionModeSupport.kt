package com.freebuff.terminal

import android.content.Context
import android.system.Os
import java.io.File
import java.util.concurrent.TimeUnit

enum class ExecutionMode(val title: String, val detail: String) {
    NORMAL("Normal", "App permissions"),
    ROOT("Root", "Magisk root · UID 0"),
    ADB("ADB shell", "Android shell · UID 2000"),
    SHIZUKU("Shizuku", "Shizuku rish shell"),
}

data class PreparedLaunch(
    val executable: String,
    val arguments: Array<String>,
    val environment: Array<String>,
    val workingDirectory: String,
)

object ExecutionModeSupport {
    private const val SHARED_ROOT = "/data/local/tmp/freebuff-terminal-runtime"
    private const val SHELL_HOME = "/data/local/tmp/freebuff-terminal-shell-home"
    private const val ROOT_HOME = "/data/local/tmp/freebuff-terminal-root-home"
    private const val WORK_DIR = "/data/local/tmp/freebuff-terminal-work"

    fun hasRish(context: Context): Boolean {
        val dir = File(context.filesDir, "shizuku")
        return File(dir, "rish").canExecute() && File(dir, "rish_shizuku.dex").isFile
    }

    fun prepare(
        context: Context,
        setup: RuntimeSetup.Setup,
        requestedCwd: String,
        mode: ExecutionMode,
        loginOnly: Boolean,
    ): PreparedLaunch {
        val appShim = installXdgOpen(context)
        return when (mode) {
            ExecutionMode.NORMAL -> {
                val home = File(context.filesDir, "home/normal").apply { mkdirs() }
                val tmp = File(home, "tmp").apply { mkdirs() }
                PreparedLaunch(
                    executable = setup.loaderPath,
                    arguments = engineArgs(setup.loaderPath, setup.libDir, setup.binPath, loginOnly),
                    environment = environment(
                        home.absolutePath, tmp.absolutePath, setup.binDir, setup.libDir,
                        appShim.parentFile!!.absolutePath, setup.rgPath
                    ),
                    workingDirectory = requestedCwd,
                )
            }

            ExecutionMode.ROOT -> {
                val su = findSu() ?: error("Magisk su was not found. Install/enable Magisk first.")
                val home = ROOT_HOME
                val tmp = "$ROOT_HOME/tmp"
                val script = rootScript(
                    home, tmp, setup.binDir, setup.libDir, setup.binPath, setup.loaderPath,
                    appShim.parentFile!!.absolutePath, setup.rgPath, requestedCwd, loginOnly
                )
                PreparedLaunch(su, arrayOf("-c", script), emptyArray(), requestedCwd)
            }

            ExecutionMode.ADB -> {
                val su = findSu() ?: error("ADB shell mode on this rooted phone needs Magisk su to switch to UID 2000.")
                stageRuntimeWithRoot(su, setup, appShim)
                val sharedBin = "$SHARED_ROOT/freebuff"
                val sharedLib = "$SHARED_ROOT/glibc"
                val sharedRg = if (setup.rgPath != null) "$SHARED_ROOT/rg/rg" else null
                val home = SHELL_HOME
                val cwd = resolveSharedCwd(requestedCwd)
                val script = shellScript(
                    home, "$home/tmp", "$SHARED_ROOT/bin", sharedBin, sharedLib,
                    "$sharedBin/freebuff", "$sharedLib/ld-linux-aarch64.so.1",
                    "$SHARED_ROOT/bin", sharedRg, cwd, loginOnly
                )
                PreparedLaunch(su, arrayOf("2000", "-c", script), emptyArray(), cwd)
            }

            ExecutionMode.SHIZUKU -> {
                val rish = File(context.filesDir, "shizuku/rish")
                val dex = File(context.filesDir, "shizuku/rish_shizuku.dex")
                if (!rish.isFile || !dex.isFile) {
                    error("Shizuku is not configured yet. Choose “Import Shizuku files” and select rish + rish_shizuku.dex exported by the Shizuku app.")
                }
                try { Os.chmod(rish.absolutePath, 0x1ED) } catch (_: Exception) {}
                val rishEnv = arrayOf(
                    "RISH_APPLICATION_ID=\${context.packageName}",
                    "RISH_PRESERVE_ENV=1",
                )
                val uid = runRish(rish, rishEnv, "id -u")
                    .lineSequence().mapNotNull { it.trim().toIntOrNull() }.lastOrNull()
                    ?: error("Could not obtain Shizuku shell identity. Start Shizuku and grant Freebuff permission.")
                val runtime = if (uid == 0) {
                    RuntimePaths(setup.binDir, setup.libDir, setup.binPath, setup.loaderPath, setup.rgPath, appShim.parentFile!!.absolutePath)
                } else {
                    stageRuntimeThroughRish(context, rish, rishEnv, setup, appShim)
                }
                val home = "/data/local/tmp/freebuff-terminal-shizuku-home-$uid"
                val cwd = resolveSharedCwd(requestedCwd)
                val script = shellScript(
                    home, "$home/tmp", runtime.shimDir, runtime.binDir, runtime.libDir,
                    runtime.binPath, runtime.loaderPath, runtime.shimDir, runtime.rgPath,
                    cwd, loginOnly
                )
                PreparedLaunch(rish.absolutePath, arrayOf("-c", script), rishEnv + environment(
                    home, "$home/tmp", runtime.binDir, runtime.libDir,
                    runtime.shimDir, runtime.rgPath
                ), cwd)
            }
        }
    }

    private data class RuntimePaths(
        val binDir: String,
        val libDir: String,
        val binPath: String,
        val loaderPath: String,
        val rgPath: String?,
        val shimDir: String,
    )

    private fun engineArgs(loader: String, libDir: String, binPath: String, loginOnly: Boolean): Array<String> =
        if (loginOnly) arrayOf(loader, "--library-path", libDir, binPath, "login")
        else arrayOf(loader, "--library-path", libDir, binPath)

    private fun environment(
        home: String,
        tmp: String,
        binDir: String,
        libDir: String,
        shimDir: String,
        rgPath: String?,
    ): Array<String> = buildList {
        add("HOME=$home")
        add("XDG_CONFIG_HOME=$home/.config")
        add("FREEBUFF_CONFIG_DIR=$home/.config/manicode")
        add("TERM=xterm-256color")
        add("PATH=$shimDir:$binDir:$libDir:/system/bin:/system/xbin")
        add("LD_LIBRARY_PATH=$libDir")
        add("TMPDIR=$tmp")
        add("CODEBUFF_WASM_DIR=$binDir")
        add("CODEBUFF_IS_BINARY=true")
        add("FREEBUFF_MODE=true")
        add("DISPLAY=:0")
        if (rgPath != null) add("CODEBUFF_RG_PATH=$rgPath")
    }.toTypedArray()

    private fun installXdgOpen(context: Context): File {
        val dir = File(context.filesDir, "bin").apply { mkdirs() }
        val script = File(dir, "xdg-open")
        script.writeText(
            "#!/system/bin/sh\n" +
                "URL=\"\${1:-}\"\n" +
                "case \"\$URL\" in http://*|https://*) ;; *) exit 2 ;; esac\n" +
                "exec /system/bin/am start -a android.intent.action.VIEW -d \"\$URL\"\n"
        )
        Os.chmod(script.absolutePath, 0x1ED)
        return script
    }

    private fun findSu(): String? =
        listOf("/system/bin/su", "/system/xbin/su", "/sbin/su")
            .firstOrNull { File(it).canExecute() }

    private fun stageRuntimeWithRoot(su: String, setup: RuntimeSetup.Setup, shim: File) {
        val commands = buildString {
            append("rm -rf ").append(q(SHARED_ROOT)).append("; ")
            append("mkdir -p ").append(q(SHARED_ROOT)).append(" ").append(q("$SHARED_ROOT/bin")).append("; ")
            append("cp -R ").append(q(setup.binDir)).append(" ").append(q("$SHARED_ROOT/freebuff")).append("; ")
            append("cp -R ").append(q(setup.libDir)).append(" ").append(q("$SHARED_ROOT/glibc")).append("; ")
            if (setup.rgPath != null) {
                append("mkdir -p ").append(q("$SHARED_ROOT/rg")).append("; ")
                append("cp -R ").append(q(File(setup.rgPath).parentFile!!.absolutePath + "/." )).append(" ").append(q("$SHARED_ROOT/rg")).append("; ")
            }
            append("cp ").append(q(shim.absolutePath)).append(" ").append(q("$SHARED_ROOT/bin/xdg-open")).append("; ")
            append("chmod -R a+rX ").append(q(SHARED_ROOT)).append("; ")
            append("chmod 755 ").append(q("$SHARED_ROOT/freebuff/freebuff")).append(" ")
                .append(q("$SHARED_ROOT/glibc/ld-linux-aarch64.so.1")).append(" ")
                .append(q("$SHARED_ROOT/bin/xdg-open")).append("; ")
            append("mkdir -p ").append(q(WORK_DIR)).append("; chmod 777 ").append(q(WORK_DIR))
        }
        runSu(su, commands)
    }

    private fun stageRuntimeThroughRish(
        context: Context,
        rish: File,
        rishEnv: Array<String>,
        setup: RuntimeSetup.Setup,
        shim: File,
    ): RuntimePaths {
        val external = context.getExternalFilesDir(null)
            ?: error("Shared app storage is unavailable for Shizuku shell mode.")
        val source = File(external, "freebuff-runtime-source")
        copyDirectory(File(setup.binDir), File(source, "freebuff"))
        copyDirectory(File(setup.libDir), File(source, "glibc"))
        if (setup.rgPath != null) copyDirectory(File(setup.rgPath).parentFile!!, File(source, "rg"))
        File(source, "bin").mkdirs()
        File(shim.absolutePath).copyTo(File(source, "bin/xdg-open"), overwrite = true)

        val stage = buildString {
            append("rm -rf ").append(q(SHARED_ROOT)).append("; ")
            append("mkdir -p ").append(q(SHARED_ROOT)).append("; ")
            append("cp -R ").append(q(File(source, "freebuff").absolutePath)).append(" ").append(q("$SHARED_ROOT/freebuff")).append("; ")
            append("cp -R ").append(q(File(source, "glibc").absolutePath)).append(" ").append(q("$SHARED_ROOT/glibc")).append("; ")
            if (setup.rgPath != null) {
                append("cp -R ").append(q(File(source, "rg").absolutePath)).append(" ").append(q("$SHARED_ROOT/rg")).append("; ")
            }
            append("mkdir -p ").append(q("$SHARED_ROOT/bin")).append("; ")
            append("cp ").append(q(File(source, "bin/xdg-open").absolutePath)).append(" ").append(q("$SHARED_ROOT/bin/xdg-open")).append("; ")
            append("chmod -R a+rX ").append(q(SHARED_ROOT)).append("; ")
            append("chmod 755 ").append(q("$SHARED_ROOT/freebuff/freebuff")).append(" ")
                .append(q("$SHARED_ROOT/glibc/ld-linux-aarch64.so.1")).append(" ")
                .append(q("$SHARED_ROOT/bin/xdg-open"))
        }
        runRish(rish, rishEnv, stage)
        return RuntimePaths(
            "$SHARED_ROOT/freebuff",
            "$SHARED_ROOT/glibc",
            "$SHARED_ROOT/freebuff/freebuff",
            "$SHARED_ROOT/glibc/ld-linux-aarch64.so.1",
            if (setup.rgPath != null) "$SHARED_ROOT/rg/rg" else null,
            "$SHARED_ROOT/bin",
        )
    }

    private fun rootScript(
        home: String, tmp: String, binDir: String, libDir: String,
        binPath: String, loaderPath: String, shimDir: String, rgPath: String?,
        cwd: String, loginOnly: Boolean,
    ): String {
        val base = environment(home, tmp, binDir, libDir, shimDir, rgPath)
        val vars = base.joinToString("; ") {
            val key = it.substringBefore("=")
            val value = it.substringAfter("=")
            "export $key=\${q(value)}"
        }
        val run = engineCommand(loaderPath, libDir, binPath, loginOnly)
        return "mkdir -p \${q(home)} \${q(tmp)}; chmod 700 \${q(home)} \${q(tmp)}; " +
            "cd \${q(cwd)} 2>/dev/null || cd \${q(WORK_DIR)} 2>/dev/null || true; " +
            "$vars; umask 077; $run"
    }

    private fun shellScript(
        home: String, tmp: String, binDir: String, libDir: String,
        binPath: String, loaderPath: String, shimDir: String, rgPath: String?,
        cwd: String, loginOnly: Boolean,
    ): String {
        val base = environment(home, tmp, binDir, libDir, shimDir, rgPath)
        val vars = base.joinToString("; ") {
            val key = it.substringBefore("=")
            val value = it.substringAfter("=")
            "export $key=\${q(value)}"
        }
        val run = engineCommand(loaderPath, libDir, binPath, loginOnly)
        return "mkdir -p \${q(home)} \${q(tmp)} \${q(WORK_DIR)}; chmod 700 \${q(home)} \${q(tmp)}; " +
            "cd \${q(cwd)} 2>/dev/null || cd \${q(WORK_DIR)}; " +
            "$vars; umask 077; $run"
    }

    private fun engineCommand(loader: String, libDir: String, binPath: String, loginOnly: Boolean): String {
        val tail = if (loginOnly) " login" else ""
        return "exec \${q(loader)} --library-path \${q(libDir)} \${q(binPath)}$tail"
    }

    private fun resolveSharedCwd(requested: String): String =
        if (requested.startsWith("/data/user/") || requested.startsWith("/data/data/")) WORK_DIR else requested

    private fun runSu(su: String, command: String): String {
        val process = ProcessBuilder(su, "-c", command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        if (!process.waitFor(180, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("Timed out while preparing the privileged Freebuff runtime.")
        }
        if (process.exitValue() != 0) {
            error("Could not prepare the shell runtime (exit \${process.exitValue()}): \${output.take(500)}")
        }
        return output
    }

    private fun runRish(rish: File, env: Array<String>, command: String): String {
        val builder = ProcessBuilder(rish.absolutePath, "-c", command).redirectErrorStream(true)
        env.forEach { item ->
            builder.environment()[item.substringBefore("=")] = item.substringAfter("=")
        }
        val process = builder.start()
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("Shizuku did not answer. Confirm that its service is running and Freebuff has permission.")
        }
        val output = process.inputStream.bufferedReader().use { it.readText() }
        if (process.exitValue() != 0) {
            error("Shizuku command failed (exit \${process.exitValue()}): \${output.take(500)}")
        }
        return output
    }

    private fun copyDirectory(source: File, target: File) {
        if (target.exists()) target.deleteRecursively()
        source.copyRecursively(target, overwrite = true)
    }

    private fun q(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
