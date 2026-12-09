package moe.starmoe.box.save

import moe.starmoe.box.root.RootShell

/** One account's `_player` object, cut out of its decrypted save. [player] is exactly the game's text. */
class FoundSave(
    val server: GameServer,
    val info: SaveInfo,
    val player: ByteArray,
    /** Where it was read from, for display. */
    val source: String,
    /** File modification time, Unix milliseconds (0 when unknown). */
    val modifiedAt: Long,
) {
    val key: String get() = "${server.id}/${info.accountId}"
}

sealed interface ScanResult {
    data object NotInstalled : ScanResult
    /** The game is installed but no account save could be read; [detail] says why. */
    data class NoSave(val detail: String? = null) : ScanResult
    /** Root is not available, so the app-private save directory cannot be read. */
    data object NeedsRoot : ScanResult
    /** Saves decrypted, but none had an account id this app knows how to read (the game changed its format). */
    data object Unreadable : ScanResult
    class Found(val saves: List<FoundSave>) : ScanResult
}

/**
 * Reads the saves of one game build **as root**: native `su` when the phone has it, else Shizuku running as
 * root. Our Notes 1.3.1 moved them into the app-private `/data/user/0/<package>/files/<hex hash>/` directory,
 * which only root can enter; the old `Android/data` directory is still scanned so versions before 1.3.1 keep
 * working (after the migration it is empty). Every small file in an account directory is offered to
 * [SaveCollector].
 */
object RootSaveSource {
    fun scan(server: GameServer, progress: (String) -> Unit): ScanResult {
        if (!RootShell.isRoot()) return ScanResult.NeedsRoot
        var installed = false
        val collector = SaveCollector(server)
        val notes = ArrayList<String>()
        var internalListed = false
        var internalDirs = 0
        var internalFiles = 0
        for (pkg in server.packageNames) {
            if (!isInstalled(pkg)) continue
            installed = true
            // 1.3.1+ keeps saves in app-private storage. Native su inherits the app's per-app mount namespace,
            // where other apps' entries under /data/user/0 are hidden; /proc/1/root reaches the global view.
            for (root in internalRoots(pkg)) {
                val result = scanRoot(server, pkg, root, collector, progress)
                internalFiles += result.files
                if (result.listed) internalListed = true
                if (result.dirs > 0) {
                    internalDirs += result.dirs
                    break
                }
                result.error?.let { notes += it }
            }
            // Versions before 1.3.1 kept saves in Android/data; after the migration that directory is empty.
            scanRoot(server, pkg, GameServer.filesDir(pkg), collector, progress)
        }
        return when {
            !installed -> ScanResult.NotInstalled
            collector.isEmpty && collector.unreadable > 0 -> ScanResult.Unreadable
            collector.isEmpty -> ScanResult.NoSave(noSaveDetail(internalListed, internalDirs, internalFiles, notes))
            else -> ScanResult.Found(collector.saves())
        }
    }

    /** A short reason for the UI when the scan read no save. */
    private fun noSaveDetail(listed: Boolean, dirs: Int, files: Int, notes: List<String>): String = when {
        files > 0 -> "账号目录里有 $files 个文件，但都不是能解密的存档"
        dirs > 0 -> "账号目录里没有文件"
        listed -> "存档目录里没有账号文件夹，先进一次游戏"
        notes.isNotEmpty() -> "内部存档目录读不到：${notes.first()}"
        else -> "没有找到存档目录"
    }

    private fun isInstalled(pkg: String): Boolean {
        val path = runCatching { RootShell.run("pm", "path", pkg) }.getOrNull() ?: return false
        return path.ok && path.text.contains("package:")
    }

    /** The app-private directory: the plain path first, then the global-namespace view via init's root. */
    private fun internalRoots(pkg: String): List<String> {
        val plain = GameServer.internalFilesDir(pkg)
        return listOf(plain, "/proc/1/root$plain")
    }

    private class RootScan(val listed: Boolean, val dirs: Int, val files: Int, val error: String?)

    /**
     * Offers every small file in the hex-named account directories under [root]. [RootScan.listed] tells
     * whether the directory itself could be listed; [RootScan.dirs] is the number of account directories;
     * [RootScan.files] counts the files seen; [RootScan.error] explains an unreadable root.
     */
    private fun scanRoot(
        server: GameServer,
        pkg: String,
        root: String,
        collector: SaveCollector,
        progress: (String) -> Unit,
    ): RootScan {
        val top = runCatching { RootShell.run("ls", "-1p", root) }.getOrNull()
            ?: return RootScan(false, 0, 0, "$root：无法执行 ls")
        if (!top.ok) {
            return RootScan(false, 0, 0, "$root：${top.stderr.ifBlank { "ls 退出码 ${top.exitCode}" }}")
        }
        val dirs = lines(top.text).filter { it.endsWith("/") }.map { it.dropLast(1) }.filter(SaveCollector::isAccountDir)
        if (dirs.isEmpty()) return RootScan(true, 0, 0, null)
        var files = 0
        for (dir in dirs) {
            val path = "$root/$dir"
            val listing = runCatching { RootShell.run("ls", "-1p", path) }.getOrNull() ?: continue
            if (!listing.ok) continue
            val names = lines(listing.text).filterNot { it.endsWith("/") }
            files += names.size
            for (name in names) {
                val file = "$path/$name"
                val (size, mtime) = stat(file)
                if (size == 0L || size > SaveCollector.MAX_FILE) continue
                progress("${server.label}：读取 ${dir.take(8)}…/${name.take(12)}")
                val bytes = try {
                    RootShell.run("cat", file, limit = SaveCollector.MAX_FILE).takeIf { it.ok }?.stdout
                } catch (_: Exception) {
                    null
                } ?: continue
                collector.offer(bytes, "$pkg · ${name.take(12)}", mtime * 1000)
            }
        }
        return RootScan(true, dirs.size, files, null)
    }

    /** Size in bytes and mtime in seconds; -1 / 0 when stat is unavailable. */
    private fun stat(file: String): Pair<Long, Long> {
        val result = runCatching { RootShell.run("stat", "-c", "%s %Y", file) }.getOrNull()
        if (result == null || !result.ok) return -1L to 0L
        val parts = result.text.trim().split(Regex("\\s+"))
        return (parts.getOrNull(0)?.toLongOrNull() ?: -1L) to (parts.getOrNull(1)?.toLongOrNull() ?: 0L)
    }

    private fun lines(text: String) = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
}
