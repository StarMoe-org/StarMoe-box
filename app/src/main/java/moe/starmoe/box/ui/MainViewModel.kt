package moe.starmoe.box.ui

import android.app.Activity
import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.starmoe.box.BuildConfig
import moe.starmoe.box.net.AppRelease
import moe.starmoe.box.net.AppUpdates
import moe.starmoe.box.net.newerVersion
import moe.starmoe.box.net.isExpiredLogin
import moe.starmoe.box.net.EXPIRED_LOGIN_MESSAGE
import moe.starmoe.box.net.ApiException
import moe.starmoe.box.net.Passport
import moe.starmoe.box.net.PassportUser
import moe.starmoe.box.net.SavesApi
import moe.starmoe.box.net.StoredSave
import moe.starmoe.box.save.FoundSave
import moe.starmoe.box.save.GameServer
import moe.starmoe.box.save.RootSaveSource
import moe.starmoe.box.save.SafSaveSource
import moe.starmoe.box.save.SaveCollector
import moe.starmoe.box.save.SaveExport
import moe.starmoe.box.save.ScanResult
import moe.starmoe.box.root.RootShell
import moe.starmoe.box.shizuku.ShizukuShell

/** Per-save upload state, keyed by [FoundSave.key]. */
sealed interface UploadState {
    data object Idle : UploadState
    data object Uploading : UploadState
    class Done(val stored: StoredSave, val changed: Boolean) : UploadState
    class Failed(val message: String) : UploadState
}

sealed interface ServerScan {
    data object NotScanned : ServerScan
    data object Scanning : ServerScan
    data object NotInstalled : ServerScan
    /** Root is not available, so the app-private save directory cannot be read. */
    data object NeedsRoot : ServerScan
    /** The game is installed but no save could be read; [detail] says why. */
    data class NoSave(val detail: String? = null) : ServerScan
    /** Saves decrypted, but no account id could be read from them: the game changed its save format. */
    data object Unreadable : ServerScan
    class Failed(val message: String) : ServerScan
    class Found(val saves: List<FoundSave>) : ServerScan
}

data class UiState(
    val passportConfigured: Boolean = true,
    val loginExpired: Boolean = false,
    val checkingUpdate: Boolean = false,
    val updateMessage: String? = null,
    val release: AppRelease? = null,
    val user: PassportUser? = null,
    val signingIn: Boolean = false,
    val shizuku: ShizukuShell.Status = ShizukuShell.Status.NOT_RUNNING,
    /** Native su first, Shizuku-as-root as fallback. */
    val root: RootShell.Status = RootShell.Status.UNKNOWN,
    /** Why the last root request failed, shown next to [root] when it is DENIED. */
    val rootError: String? = null,
    val requestingRoot: Boolean = false,
    val scans: Map<GameServer, ServerScan> = GameServer.entries.associateWith { ServerScan.NotScanned },
    val importing: Boolean = false,
    val progress: String? = null,
    val uploads: Map<String, UploadState> = emptyMap(),
    val stored: List<StoredSave> = emptyList(),
    /** Saves read from a picked folder or files; the user named their server when picking. */
    val picked: List<FoundSave> = emptyList(),
    val message: String? = null,
    val exporting: Boolean = false,
) {
    val scanning get() = scans.values.any { it is ServerScan.Scanning }
    val busy get() = scanning || importing
    val found get() = scans.values.filterIsInstance<ServerScan.Found>().flatMap { it.saves }.let { scanned ->
        scanned + picked.filterNot { p -> scanned.any { it.key == p.key } }
    }
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    // Kept in the ViewModel so rotation while the document picker is open retains the selected snapshot.
    private var pendingExport: FoundSave? = null

    fun prepareExport(save: FoundSave): String? {
        if (pendingExport != null || _state.value.exporting) return null
        pendingExport = save
        _state.update { it.copy(exporting = true) }
        return SaveExport.fileName(save)
    }

    fun completeExport(uri: Uri?) {
        val save = pendingExport ?: run {
            if (uri != null) _state.update { it.copy(message = "应用已重启，请重新选择存档导出。") }
            return
        }
        pendingExport = null
        if (uri == null) {
            _state.update { it.copy(exporting = false) }
            return
        }
        _state.update { it.copy(exporting = true) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    val output = resolver.openOutputStream(uri, "wt") ?: error("无法打开目标文件")
                    output.use { it.write(SaveExport.encode(save)) }
                }
                _state.update { it.copy(message = "已导出玩家数据备份") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = "导出失败：${e.message ?: e.javaClass.simpleName}") }
            } finally {
                _state.update { it.copy(exporting = false) }
            }
        }
    }

    private val passport = Passport(application)
    private val api = SavesApi()
    private val updatePrefs = application.getSharedPreferences("updates", 0)

    fun checkUpdate(manual: Boolean = true) {
        if (_state.value.checkingUpdate) return
        if (!manual && System.currentTimeMillis() - updatePrefs.getLong("lastCheck", 0) < 86400000L) return
        viewModelScope.launch {
            _state.update { it.copy(checkingUpdate = true) }
            try {
                val release = AppUpdates().latest()
                updatePrefs.edit().putLong("lastCheck", System.currentTimeMillis())
                    .putString("releaseVersion", release.version).putString("releaseNotes", release.notes)
                    .putString("releaseUrl", release.url).apply()
                val newer = newerVersion(release.version, BuildConfig.VERSION_NAME)
                _state.update { it.copy(release = release.takeIf { newer },
                    updateMessage = if (newer) "发现新版本 ${release.version}" else "当前已是最新版本") }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                if (manual) _state.update { it.copy(updateMessage = "检查更新失败，请检查网络后重试。") }
            } finally { _state.update { it.copy(checkingUpdate = false) } }
        }
    }


    private val _state = MutableStateFlow(UiState(passportConfigured = passport.configured,
        loginExpired = updatePrefs.getBoolean("loginExpired", false),
        release = updatePrefs.getString("releaseVersion", null)?.takeIf { newerVersion(it, BuildConfig.VERSION_NAME) }?.let {
            AppRelease(it, updatePrefs.getString("releaseNotes", "").orEmpty(), updatePrefs.getString("releaseUrl", "").orEmpty())
        }))
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        refreshRoot()
        viewModelScope.launch { loadUser() }
        checkUpdate(false)
    }

    /** Refreshes the root state without prompting: native su is detected, Shizuku-as-root is probed. */
    fun refreshRoot() {
        _state.update { it.copy(shizuku = ShizukuShell.status()) }
        viewModelScope.launch {
            val status = withContext(Dispatchers.IO) { RootShell.status() }
            val error = if (status == RootShell.Status.DENIED) RootShell.lastError() else null
            _state.update { it.copy(root = status, rootError = error) }
        }
    }

    /** Asks the root manager for permission (shows the su prompt) and updates the card. */
    fun requestRoot() {
        if (_state.value.requestingRoot) return
        viewModelScope.launch {
            _state.update { it.copy(requestingRoot = true) }
            val granted = withContext(Dispatchers.IO) { RootShell.request() }
            val status = withContext(Dispatchers.IO) { RootShell.status() }
            val error = RootShell.lastError()
            _state.update { it.copy(root = status, rootError = error, requestingRoot = false) }
            if (!granted) {
                _state.update {
                    it.copy(message = "没有获得 root 权限：${error ?: "请在 root 管理器里允许本应用。"}")
                }
            }
        }
    }

    fun requestShizuku() = ShizukuShell.requestPermission()

    fun dismissMessage() = _state.update { it.copy(message = null) }

    private suspend fun loadUser() {
        if (!passport.signedIn) {
            _state.update { it.copy(user = null, stored = emptyList()) }
            return
        }
        val user = passport.user()
        _state.update { it.copy(user = user) }
        refreshStored()
    }

    fun signIn(activity: Activity) {
        if (!passport.configured) {
            _state.update { it.copy(message = "这个版本没有配置 Passport 应用 ID，无法登录。") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(signingIn = true) }
            try {
                passport.signIn(activity)
                updatePrefs.edit().putBoolean("loginExpired", false).apply()
                _state.update { it.copy(loginExpired = false) }
                loadUser()
            } catch (e: Exception) {
                _state.update { it.copy(message = "登录没有完成：${describe(e)}") }
            } finally {
                _state.update { it.copy(signingIn = false) }
            }
        }
    }

    fun signOut(activity: Activity) {
        viewModelScope.launch {
            runCatching { passport.signOut(activity) }
            _state.update { it.copy(user = null, stored = emptyList(), uploads = emptyMap()) }
        }
    }

    fun refreshStored() {
        if (!passport.signedIn) return
        viewModelScope.launch {
            try {
                val list = api.list(passport.accessToken())
                _state.update { it.copy(stored = list) }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = "刷新失败：${describe(e)}") }
                handleAuthFailure(e)
            }
        }
    }

    /** Reads both builds' saves as root: 1.3.1+ keeps them in app-private storage. */
    fun scan() {
        if (_state.value.scanning) return
        refreshRoot()
        viewModelScope.launch {
            _state.update { s -> s.copy(scans = GameServer.entries.associateWith { ServerScan.Scanning }, uploads = emptyMap()) }
            for (server in GameServer.entries) {
                val result = withContext(Dispatchers.IO) {
                    try {
                        scanRoot(server)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ServerScan.Failed(e.message ?: e.javaClass.simpleName)
                    }
                }
                _state.update { it.copy(scans = it.scans + (server to result)) }
            }
            val status = withContext(Dispatchers.IO) { RootShell.status() }
            val error = if (status == RootShell.Status.DENIED) RootShell.lastError() else null
            _state.update { it.copy(progress = null, root = status, rootError = error) }
        }
    }

    private fun progress(text: String) = _state.update { it.copy(progress = text) }

    private fun scanRoot(server: GameServer): ServerScan =
        when (val r = RootSaveSource.scan(server, ::progress)) {
            ScanResult.NotInstalled -> ServerScan.NotInstalled
            is ScanResult.NoSave -> ServerScan.NoSave(r.detail)
            ScanResult.NeedsRoot -> ServerScan.NeedsRoot
            ScanResult.Unreadable -> ServerScan.Unreadable
            is ScanResult.Found -> ServerScan.Found(r.saves)
        }

    /** Reads a folder the user picked (e.g. the account folder copied out of the game's private storage). */
    fun importTree(tree: Uri, server: GameServer) = importWith(server, "这个文件夹里没有所选服务器的存档或 Box 备份。") { resolver, collector ->
        SafSaveSource.walkTree(resolver, tree, collector, ::progress)
    }

    /** Reads files the user picked: save files, the PC tool's zip, or a Box JSON export. */
    fun importFiles(uris: List<Uri>, server: GameServer) = importWith(server, "选择的文件里没有所选服务器的存档或 Box 备份。") { resolver, collector ->
        SafSaveSource.readDocuments(resolver, uris, collector, ::progress)
    }

    private fun importWith(
        server: GameServer,
        emptyMessage: String,
        read: (android.content.ContentResolver, SaveCollector) -> Unit,
    ) {
        if (_state.value.importing) return
        viewModelScope.launch {
            _state.update { it.copy(importing = true) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val collector = SaveCollector(server)
                    read(getApplication<Application>().contentResolver, collector)
                    collector.saves() to collector.unreadable
                }
            }
            _state.update { it.copy(importing = false, progress = null) }
            result.onSuccess { (found, unreadable) ->
                if (found.isEmpty()) {
                    _state.update { it.copy(message = if (unreadable > 0) UNREADABLE_MESSAGE else emptyMessage) }
                } else {
                    _state.update { s ->
                        val kept = s.picked.filterNot { old -> found.any { it.key == old.key } }
                        s.copy(picked = kept + found, message = "找到 ${found.size} 个账号")
                    }
                }
            }.onFailure { e ->
                _state.update { it.copy(message = "读取失败：${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    fun upload(save: FoundSave) {
        if (!passport.signedIn) {
            _state.update { it.copy(message = "请先登录 StarMoe 通行证。") }
            return
        }
        val key = save.key
        if (_state.value.uploads[key] == UploadState.Uploading) return
        viewModelScope.launch {
            setUpload(key, UploadState.Uploading)
            try {
                val result = api.upload(passport.accessToken(), save.server.id, save.player)
                setUpload(key, UploadState.Done(result.stored(), result.changed))
                refreshStored()
            } catch (e: Exception) {
                setUpload(key, UploadState.Failed(describe(e)))
                handleAuthFailure(e)
            }
        }
    }

    fun uploadAll() = _state.value.found.forEach { upload(it) }

    /** Clears what was read from picked folders or files. */
    fun clearPicked() = _state.update { it.copy(picked = emptyList()) }

    fun deleteStored(save: StoredSave) {
        viewModelScope.launch {
            try {
                api.delete(passport.accessToken(), save.server, save.accountId)
                _state.update { it.copy(stored = it.stored.filterNot { s -> s.server == save.server && s.accountId == save.accountId }) }
            } catch (e: Exception) {
                _state.update { it.copy(message = "删除失败：${describe(e)}") }
                handleAuthFailure(e)
            }
        }
    }

    private fun setUpload(key: String, state: UploadState) = _state.update { it.copy(uploads = it.uploads + (key to state)) }

    private fun handleAuthFailure(e: Exception) {
        if (isExpiredLogin(e)) {
            passport.forget()
            updatePrefs.edit().putBoolean("loginExpired", true).apply()
            _state.update { it.copy(user = null, stored = emptyList(), loginExpired = true, message = EXPIRED_LOGIN_MESSAGE) }
        }
    }

    private fun describe(e: Exception): String = when {
        isExpiredLogin(e) -> EXPIRED_LOGIN_MESSAGE
        e is ApiException -> when (e.code) {
            "too_soon" -> "上传太频繁，${e.retryAfter ?: 30} 秒后再试"
            "invalid_save" -> "服务器认不出这份存档"
            "too_large" -> "存档太大"
            "insufficient_scope" -> "账号没有上传权限（请联系管理员）"
            "invalid_token", "signed_out" -> "登录已过期"
            else -> "服务器错误（${e.status}${e.code?.let { " $it" } ?: ""}）"
        }
        generateSequence<Throwable>(e) { it.cause }.take(16).any { it is java.net.UnknownHostException || it is java.net.ConnectException } -> "连不上服务器"
        generateSequence<Throwable>(e) { it.cause }.take(16).any { it is java.net.SocketTimeoutException } -> "连接超时"
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun moe.starmoe.box.net.UploadResult.stored() = save
}

/** Shown when files decrypted to a `_player` but no account id could be read: the game changed its save format. */
private const val UNREADABLE_MESSAGE = "找到了存档，但读不出账号 ID，可能是游戏更新改了存档格式。请把情况反馈给我们。"
