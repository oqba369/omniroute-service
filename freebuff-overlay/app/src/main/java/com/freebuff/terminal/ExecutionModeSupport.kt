package com.freebuff.terminal

import android.content.Context
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * Elevated execution is deliberately isolated from the Freebuff agent.
 *
 * The Freebuff CLI always runs as this app's normal Android UID. These
 * backends are only used for the fixed, read-only device diagnostics below;
 * they do not expose an arbitrary root shell to the agent.
 */
enum class ExecutionMode(val title: String, val detail: String) {
    NORMAL("Normal", "App UID"),
    ROOT("Root", "Magisk su · UID 0"),
    ADB("ADB shell", "Shizuku shell UID 2000"),
    SHIZUKU("Shizuku", "Shizuku-authorized diagnostics"),
}

enum class DeviceDiagnostic(val title: String, val argv: List<String>) {
    IDENTITY("Current identity", listOf("/system/bin/id")),
    DEVICE_INFO("Device and Android version", listOf("/system/bin/getprop", "ro.product.model")),
    ANDROID_VERSION("Android release and SDK", listOf("/system/bin/getprop", "ro.build.version.release")),
    NETWORK_INTERFACES("Network interfaces", listOf("/system/bin/ip", "address")),
    NETWORK_ROUTES("Network routes", listOf("/system/bin/ip", "route")),
    WIFI_STATUS("Wi-Fi service status", listOf("/system/bin/dumpsys", "wifi")),
    STORAGE("Storage usage", listOf("/system/bin/df", "-h")),
    THIRD_PARTY_APPS("User-installed package names", listOf("/system/bin/pm", "list", "packages", "-3")),
}

object ExecutionModeSupport {
    private const val COMMAND_TIMEOUT_SECONDS = 20L
    private const val MAX_OUTPUT_CHARS = 12000

    private fun shizukuDir(context: Context) = File(context.filesDir, "shizuku")
    private fun rishFile(context: Context) = File(shizukuDir(context), "rish")
    private fun rishDexFile(context: Context) = File(shizukuDir(context), "rish_shizuku.dex")

    fun hasRish(context: Context): Boolean =
        rishFile(context).isFile && rishDexFile(context).isFile

    fun describe(mode: ExecutionMode): String = when (mode) {
        ExecutionMode.NORMAL -> "Runs the selected read-only diagnostic as the Freebuff app UID."
        ExecutionMode.ROOT -> "Requests Magisk/su authorization for the selected read-only diagnostic only. Freebuff itself remains sandboxed."
        ExecutionMode.ADB -> "Uses Shizuku only when its server identity is Android shell UID 2000. On Android 8, Shizuku must be started from a computer with ADB, or by another supported setup."
        ExecutionMode.SHIZUKU -> "Uses Shizuku's rish bridge after you import its two exported files and grant this app access."
    }

    fun run(context: Context, mode: ExecutionMode, diagnostic: DeviceDiagnostic): String {
        return when (mode) {
            ExecutionMode.NORMAL -> runProcess(diagnostic.argv)
            ExecutionMode.ROOT -> {
                val su = findSu() ?: error("Magisk su was not found. Install and enable a root manager first.")
                runProcess(listOf(su, "-c", shellQuote(diagnostic.argv)))
            }
            ExecutionMode.ADB -> {
                val uid = shizukuUid(context)
                if (uid != 2000) {
                    error("ADB mode needs Shizuku running with Android shell UID 2000. Current Shizuku UID: $uid. On Android 8, start Shizuku using ADB from a computer.")
                }
                runRish(context, shellQuote(diagnostic.argv))
            }
            ExecutionMode.SHIZUKU -> {
                val uid = shizukuUid(context)
                if (uid != 0 && uid != 2000) {
                    error("Unexpected Shizuku identity UID $uid. Expected root (0) or Android shell (2000).")
                }
                runRish(context, shellQuote(diagnostic.argv))
            }
        }
    }

    private fun findSu(): String? =
        listOf("/system/bin/su", "/system/xbin/su", "/sbin/su")
            .firstOrNull { File(it).canExecute() }

    private fun shizukuUid(context: Context): Int {
        val rish = rishFile(context)
        val dex = rishDexFile(context)
        if (!rish.isFile || !dex.isFile) {
            error("Shizuku files are missing. Use the mode menu → Import Shizuku files, and select rish followed by rish_shizuku.dex.")
        }
        rish.setExecutable(true, false)
        val output = runRish(context, "id -u")
        return output.lineSequence().mapNotNull { it.trim().toIntOrNull() }.lastOrNull()
            ?: error("Shizuku did not return a numeric UID. Start its service and grant Freebuff permission.")
    }

    private fun runRish(context: Context, command: String): String {
        val rish = rishFile(context)
        if (!rish.isFile || !rishDexFile(context).isFile) {
            error("Shizuku is not configured. Import rish and rish_shizuku.dex first.")
        }
        rish.setExecutable(true, false)
        val builder = ProcessBuilder(rish.absolutePath, "-c", command).redirectErrorStream(true)
        builder.environment()["RISH_APPLICATION_ID"] = context.packageName
        builder.environment()["RISH_PRESERVE_ENV"] = "1"
        return runCaptured(builder)
    }

    private fun runProcess(argv: List<String>): String =
        runCaptured(ProcessBuilder(argv).redirectErrorStream(true))

    private fun runCaptured(builder: ProcessBuilder): String {
        val process = builder.start()
        val output = StringBuilder()
        val reader = Thread {
            try {
                BufferedReader(InputStreamReader(process.inputStream)).use { input ->
                    while (true) {
                        val line = input.readLine() ?: break
                        synchronized(output) {
                            if (output.length < MAX_OUTPUT_CHARS) {
                                output.append(line).append('\n')
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // The process may be terminated after a timeout.
            }
        }.apply { isDaemon = true; start() }

        if (!process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroy()
            if (!process.waitFor(1, TimeUnit.SECONDS)) process.destroyForcibly()
            reader.join(1200)
            error("Diagnostic timed out after $COMMAND_TIMEOUT_SECONDS seconds.")
        }
        reader.join(1500)
        val result = synchronized(output) { output.toString().trim() }
        if (process.exitValue() != 0) {
            error("Command exited with status ${process.exitValue()}.${if (result.isNotEmpty()) "\n$result" else ""}")
        }
        return result.ifEmpty { "(No output)" }
    }

    private fun shellQuote(argv: List<String>): String =
        argv.joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" }
}
