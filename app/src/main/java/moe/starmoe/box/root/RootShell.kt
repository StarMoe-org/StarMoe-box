package moe.starmoe.box.root

import moe.starmoe.box.shizuku.ShizukuShell
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Runs commands as root. Native `su` (KernelSU / Magisk / APatch, or a rooted virtual machine) is preferred;
 * when the phone has no `su`, a Shizuku server that itself runs as root is used as a fallback. A non-root
 * Shizuku (the shell identity from wireless debugging) is not enough: Our Notes 1.3.1+ keeps its saves in the
 * app-private `/data/user/0/<package>/` directory, which only root can enter.
 */
object RootShell {
    enum class Status {
        /** Not checked yet. */
        UNKNOWN,
        /** Root is confirmed; [run] works. */
        GRANTED,
        /** A `su` binary exists, but root has not been requested yet. */
        PENDING,
        /** The root manager denied the request (or it timed out). */
        DENIED,
        /** No `su`, and no Shizuku running as root. */
        UNAVAILABLE,
    }

    private enum class Backend { SU, SHIZUKU }

    @Volatile private var backend: Backend? = null
    @Volatile private var suDenied = false

    /** Absolute path of the `su` that worked, and whether it runs in the global mount namespace. */
    @Volatile private var suPath: String? = null
    @Volatile private var mountMaster = false

    /** Why the last root request failed, for the UI (e.g. "su 退出码 1：Permission denied"). */
    @Volatile private var lastError: String? = null

    class Result(val exitCode: Int, val stdout: ByteArray, val stderr: String) {
        val ok get() = exitCode == 0
        val text get() = String(stdout, Charsets.UTF_8)
    }

    fun lastError(): String? = lastError

    /** Checks for a usable root path without showing a prompt (so it is safe to call on app start). */
    @Synchronized
    fun status(): Status {
        if (backend != null) return Status.GRANTED
        val hasSu = suCandidates().isNotEmpty()
        if (hasSu && !suDenied) return Status.PENDING
        // A denied su does not rule out the Shizuku fallback (e.g. a stub su next to a root Shizuku).
        if (shizukuRoot()) {
            backend = Backend.SHIZUKU
            return Status.GRANTED
        }
        return if (hasSu) Status.DENIED else Status.UNAVAILABLE
    }

    /** Asks for root; with `su` this shows the root manager's prompt and waits for the answer. */
    @Synchronized
    fun request(): Boolean = isRoot()

    /** True when commands can run as root; resolves and caches which backend works. */
    @Synchronized
    fun isRoot(): Boolean {
        if (backend != null) return true
        val failures = ArrayList<String>()
        for (path in suCandidates()) {
            // Prefer the global mount namespace (`-M`): a plain su inherits the app's per-app namespace,
            // where other apps' /data/user/0 entries are hidden. Fall back when -M is not supported.
            for (master in booleanArrayOf(true, false)) {
                val attempt = runCatching { runSu(path, arrayOf("id", "-u"), 1L shl 20, master) }
                val id = attempt.getOrNull()
                if (id != null && id.ok && id.text.trim() == "0") {
                    suPath = path
                    mountMaster = master
                    backend = Backend.SU
                    suDenied = false
                    lastError = null
                    return true
                }
                val reason = attempt.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
                    ?: buildString {
                        append("退出码 ${id!!.exitCode}")
                        if (id.stderr.isNotBlank()) append("：${id.stderr.take(120)}")
                    }
                failures += "$path${if (master) " -M" else ""} $reason"
                // A permission denial from -M means the plain form would be denied by the same policy.
                if (master && id != null && denied(id)) break
            }
        }
        if (failures.isNotEmpty()) {
            suDenied = true
            lastError = failures.take(MAX_ERRORS).joinToString("；") + if (failures.size > MAX_ERRORS) " 等" else ""
        }
        if (shizukuRoot()) {
            backend = Backend.SHIZUKU
            lastError = null
            return true
        }
        if (lastError == null) lastError = "没有找到可用的 su"
        return false
    }

    /** Runs argv as root. Only call after [isRoot] (a scan does); throws when no backend works. */
    @Synchronized
    fun run(vararg argv: String, limit: Long = 1L shl 20): Result {
        val target = backend ?: (if (isRoot()) backend else null)
            ?: throw IOException(lastError ?: "没有 root 权限")
        return when (target) {
            Backend.SU -> runSu(requireNotNull(suPath), argv, limit, mountMaster)
            Backend.SHIZUKU -> {
                val result = ShizukuShell.run(*argv, limit = limit)
                Result(result.exitCode, result.stdout, result.stderr)
            }
        }
    }

    private fun shizukuRoot(): Boolean =
        ShizukuShell.status() == ShizukuShell.Status.READY && ShizukuShell.isRoot()

    private fun denied(result: Result): Boolean =
        result.exitCode == 13 || result.stderr.contains("permission denied", ignoreCase = true)

    /**
     * The `su` binaries to try, best first: the one on the app's PATH, then the usual root-manager paths.
     * A root manager may be present while another (stub) `su` shadows it on PATH, so all are tried; paths
     * that resolve to the same file are only tried once.
     */
    @Synchronized
    private fun suCandidates(): List<String> {
        val onPath = runCatching {
            val process = ProcessBuilder("/system/bin/sh", "-c", "command -v su").start()
            val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
            process.waitFor(5, TimeUnit.SECONDS)
            output.lineSequence().firstOrNull()?.trim()?.takeIf { process.exitValue() == 0 && it.startsWith("/") }
        }.getOrNull()
        val all = buildList {
            onPath?.let { add(it) }
            addAll(SU_FALLBACK_PATHS)
        }
        return all.filter { File(it).exists() }
            .map { path -> path to runCatching { File(path).canonicalPath }.getOrDefault(path) }
            .distinctBy { it.second }
            .map { it.first }
    }

    /**
     * Runs one command through `su -c` (with `-M` when the global mount namespace is available). The first
     * call after install shows the root manager's prompt, which is why the wait is generous; a denial makes
     * `su` exit non-zero with the reason on stderr.
     */
    private fun runSu(su: String, argv: Array<out String>, limit: Long, mountMaster: Boolean): Result {
        val command = argv.joinToString(" ") { quote(it) }
        val argvList = buildList {
            add(su)
            if (mountMaster) add("-M")
            add("-c")
            add(command)
        }
        val process = ProcessBuilder(argvList).start()
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val outReader = thread(name = "su-stdout") {
            runCatching { process.inputStream.use { if (!copy(it, out, limit)) process.destroy() } }
        }
        val errReader = thread(name = "su-stderr") {
            runCatching { process.errorStream.use { copy(it, err, 64L shl 10) } }
        }
        val finished = process.waitFor(SU_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (!finished) {
            process.destroy()
            outReader.join(1000)
            errReader.join(1000)
            throw IOException("su 超时：可能没有在授权框中允许")
        }
        outReader.join(2000)
        errReader.join(2000)
        return Result(process.exitValue(), out.toByteArray(), err.toString(Charsets.UTF_8.name()).trim())
    }

    /** Copies until EOF; false when more than limit bytes came (the rest is left unread). */
    private fun copy(input: InputStream, output: ByteArrayOutputStream, limit: Long): Boolean {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return true
            total += n
            if (total > limit) return false
            output.write(buffer, 0, n)
        }
    }

    /** `su -c` takes one shell command string; quote every argument so paths with spaces stay one argument. */
    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private const val SU_TIMEOUT_SECONDS = 60L
    private const val MAX_ERRORS = 3

    /** Where root managers usually put `su`; only used when `command -v` does not find it. */
    private val SU_FALLBACK_PATHS = listOf(
        "/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/ksu/bin/su",
    )
}
