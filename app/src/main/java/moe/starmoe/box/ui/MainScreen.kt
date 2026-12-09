package moe.starmoe.box.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.starmoe.box.BuildConfig
import moe.starmoe.box.net.StoredSave
import moe.starmoe.box.root.RootShell
import moe.starmoe.box.save.FoundSave
import moe.starmoe.box.save.GameServer
import moe.starmoe.box.save.SaveExport
import moe.starmoe.box.shizuku.ShizukuShell
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: MainViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val activity = LocalContext.current as android.app.Activity
    val snackbar = remember { SnackbarHostState() }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(SaveExport.MIME_TYPE)) {
        vm.completeExport(it)
    }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            vm.dismissMessage()
        }
    }

    // Any folder or files: the user names the build first, since a copied file does not say which it is.
    var pickServer by remember { mutableStateOf<GameServer?>(null) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree: Uri? ->
        val server = pickServer
        if (tree != null && server != null) vm.importTree(tree, server)
    }
    val filesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        val server = pickServer
        if (uris.isNotEmpty() && server != null) vm.importFiles(uris, server)
    }
    var askPick by remember { mutableStateOf<PickKind?>(null) }
    askPick?.let { kind ->
        ServerPickerDialog(
            kind = kind,
            onPick = { server ->
                askPick = null
                pickServer = server
                when (kind) {
                    PickKind.FOLDER -> folderPicker.launch(null)
                    PickKind.FILES -> filesPicker.launch(arrayOf("*/*"))
                }
            },
            onDismiss = { askPick = null },
        )
    }

    var confirmDelete by remember { mutableStateOf<StoredSave?>(null) }
    confirmDelete?.let { save ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            icon = { Icon(Icons.Outlined.DeleteOutline, null) },
            title = { Text("删除云端存档？") },
            text = { Text("${serverLabel(save.server)} · ${save.accountId}\n只删除服务器上的副本，手机上的游戏数据不受影响。") },
            confirmButton = {
                TextButton(onClick = { vm.deleteStored(save); confirmDelete = null }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } },
        )
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text("StarMoe Box") },
                actions = {
                    if (state.user != null) {
                        IconButton(onClick = { vm.signOut(activity) }) {
                            Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = "退出登录")
                        }
                    }
                },
                scrollBehavior = scroll,
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { AccountCard(state, onSignIn = { vm.signIn(activity) }) }
            item {
                RootCard(
                    root = state.root,
                    rootError = state.rootError,
                    shizuku = state.shizuku,
                    requesting = state.requestingRoot,
                    onRequestRoot = vm::requestRoot,
                    onRequestShizuku = vm::requestShizuku,
                    onRefresh = vm::refreshRoot,
                )
            }
            item {
                ScanCard(
                    state = state,
                    onScan = vm::scan,
                    onPickFolder = { askPick = PickKind.FOLDER },
                    onPickFiles = { askPick = PickKind.FILES },
                )
            }
            val found = state.found
            if (found.isNotEmpty()) {
                item {
                    SectionHeader("本机存档", action = if (state.user != null && found.size > 1) "全部上传" else null, onAction = vm::uploadAll)
                }
                items(found, key = { it.key + it.source }) { save ->
                    FoundSaveCard(
                        save, state.uploads[save.key] ?: UploadState.Idle,
                        canUpload = state.user != null, exporting = state.exporting,
                        onExport = { vm.prepareExport(save)?.let { exportPicker.launch(it) } },
                        onUpload = { vm.upload(save) },
                    )
                }
            }
            if (state.user != null) {
                item { SectionHeader("云端存档", action = "刷新", onAction = vm::refreshStored) }
                if (state.stored.isEmpty()) {
                    item {
                        Text(
                            "还没有上传过存档。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                } else {
                    items(state.stored, key = { "stored/${it.server}/${it.accountId}" }) { save ->
                        StoredSaveItem(save) { confirmDelete = save }
                    }
                }
            }
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("应用更新", style = MaterialTheme.typography.titleMedium)
                        Text("当前版本 ${BuildConfig.VERSION_NAME}")
                        state.updateMessage?.let { Text(it) }
                        state.release?.let { release ->
                            if (release.notes.isNotBlank()) Text(release.notes, maxLines = 6, overflow = TextOverflow.Ellipsis)
                            Button(onClick = { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.url))) }) {
                                Text("下载新版本")
                            }
                        }
                        OutlinedButton(onClick = { vm.checkUpdate() }, enabled = !state.checkingUpdate) {
                            Text(if (state.checkingUpdate) "正在检查…" else "检查更新")
                        }
                    }
                }
            }
            item { Footnote() }
        }
    }
}

@Composable
private fun AccountCard(state: UiState, onSignIn: () -> Unit) {
    val user = state.user
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            leadingContent = { Icon(Icons.Outlined.AccountCircle, null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary) },
            headlineContent = { Text(user?.displayName ?: "StarMoe 通行证") },
            supportingContent = {
                Text(
                    when {
                        state.loginExpired -> "登录已过期，请重新登录。"
                        user != null -> user.username?.let { "@$it · 已登录" } ?: "已登录"
                        !state.passportConfigured -> "此版本未配置通行证，无法登录"
                        else -> "登录后可把存档上传到 StarMoe，在网站上查看"
                    },
                )
            },
            trailingContent = {
                if (user == null) {
                    Button(onClick = onSignIn, enabled = !state.signingIn && state.passportConfigured) {
                        if (state.signingIn) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Text(if (state.loginExpired) "重新登录" else "登录")
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun RootCard(
    root: RootShell.Status,
    rootError: String?,
    shizuku: ShizukuShell.Status,
    requesting: Boolean,
    onRequestRoot: () -> Unit,
    onRequestShizuku: () -> Unit,
    onRefresh: () -> Unit,
) {
    val context = LocalContext.current
    val granted = root == RootShell.Status.GRANTED
    val openShizuku = {
        val launch = context.packageManager.getLaunchIntentForPackage(ShizukuShell.MANAGER_PACKAGE)
        val intent = launch ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/"))
        context.startActivity(intent)
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (granted) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (granted) Icons.Outlined.CheckCircle else Icons.Outlined.Security,
                    contentDescription = null,
                    tint = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Spacer(Modifier.width(12.dp))
                Text("Root 权限", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = onRefresh) { Icon(Icons.Outlined.Refresh, contentDescription = "刷新状态") }
            }
            Text(
                when (root) {
                    RootShell.Status.GRANTED ->
                        "已获得 root 权限，可以读取游戏存档。"
                    RootShell.Status.PENDING ->
                        "已检测到 su，读取存档时会向 root 管理器申请权限。"
                    RootShell.Status.DENIED -> buildString {
                        append("root 授权被拒绝。")
                        rootError?.let { append("（$it）") }
                        append("请在 Magisk / KernelSU 的超级用户列表里允许本应用，并确认「超级用户访问权限」包含应用；然后点「申请 root 权限」重试。")
                    }
                    RootShell.Status.UNKNOWN ->
                        "正在检测 root 环境…"
                    RootShell.Status.UNAVAILABLE -> when (shizuku) {
                        ShizukuShell.Status.READY ->
                            "Shizuku 以普通 shell 身份运行，读不了应用私有目录；也没有找到可用的 su。" +
                                "请先 root 设备，或在 Shizuku 里改用「以 root 启动」。"
                        ShizukuShell.Status.NEEDS_PERMISSION ->
                            "没有找到可用的 su；Shizuku 正在运行但还没有授权给本应用。"
                        ShizukuShell.Status.UNSUPPORTED ->
                            "没有找到可用的 su；Shizuku 版本过旧。请先 root 设备（KernelSU / Magisk），" +
                                "或在带 root 的虚拟机里运行本应用。"
                        ShizukuShell.Status.NOT_RUNNING ->
                            "没有找到 su，也没有运行中的 Shizuku。请先 root 设备（KernelSU / Magisk）；" +
                                "如果已经 root，请确认本应用不在 Magisk 的 DenyList 里（DenyList 会隐藏 su），" +
                                "或在带 root 的虚拟机里运行本应用。"
                    }
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            when {
                root == RootShell.Status.PENDING || root == RootShell.Status.DENIED ->
                    FilledTonalButton(onClick = onRequestRoot, enabled = !requesting) {
                        Text(if (requesting) "正在申请…" else "申请 root 权限")
                    }
                root == RootShell.Status.UNAVAILABLE && shizuku == ShizukuShell.Status.NEEDS_PERMISSION ->
                    FilledTonalButton(onClick = onRequestShizuku) { Text("授权 Shizuku") }
                root == RootShell.Status.UNAVAILABLE && shizuku == ShizukuShell.Status.READY ->
                    FilledTonalButton(onClick = openShizuku) { Text("打开 Shizuku 并以 root 启动") }
                root == RootShell.Status.UNAVAILABLE ->
                    FilledTonalButton(onClick = openShizuku) { Text("打开 Shizuku（兜底）") }
            }
        }
    }
}

@Composable
private fun ScanCard(state: UiState, onScan: () -> Unit, onPickFolder: () -> Unit, onPickFiles: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("读取存档", style = MaterialTheme.typography.titleMedium)
            GameServer.entries.forEach { server -> ServerRow(server, state.scans[server] ?: ServerScan.NotScanned) }
            AnimatedVisibility(state.busy) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    state.progress?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Button(onClick = onScan, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Search, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    when (state.root) {
                        RootShell.Status.GRANTED -> "通过 root 扫描本机"
                        RootShell.Status.PENDING, RootShell.Status.DENIED -> "扫描本机（会申请 root）"
                        else -> "扫描本机（需要 root）"
                    },
                )
            }
            HorizontalDivider()
            Text(
                "1.3.1 起，存档在应用私有目录 /data/user/0/<包名>/files/ 下那个一长串字母数字命名的文件夹里，" +
                    "只有 root 能直接读取。也可以从那里把它复制到「下载」等普通位置，再在这里选择；" +
                    "支持 Box 导出的 JSON 和电脑取包工具生成的 zip。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onPickFolder, enabled = !state.busy, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.FolderOpen, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("选择文件夹")
                }
                OutlinedButton(onClick = onPickFiles, enabled = !state.busy, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.FileOpen, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("选择文件")
                }
            }
        }
    }
}

private enum class PickKind { FOLDER, FILES }

@Composable
private fun ServerRow(server: GameServer, scan: ServerScan) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(server.label, style = MaterialTheme.typography.bodyLarge)
            Text(server.regions, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val (text, color) = when (scan) {
            ServerScan.NotScanned -> "未扫描" to MaterialTheme.colorScheme.onSurfaceVariant
            ServerScan.Scanning -> "扫描中…" to MaterialTheme.colorScheme.primary
            ServerScan.NotInstalled -> "未安装" to MaterialTheme.colorScheme.onSurfaceVariant
            ServerScan.NeedsRoot -> "需要 root（未授权）" to MaterialTheme.colorScheme.error
            is ServerScan.NoSave -> (scan.detail ?: "没有存档，先进一次游戏") to MaterialTheme.colorScheme.onSurfaceVariant
            ServerScan.Unreadable -> "找到存档但读不出账号，可能游戏更新了格式" to MaterialTheme.colorScheme.error
            is ServerScan.Failed -> "读取失败：${scan.message}" to MaterialTheme.colorScheme.error
            is ServerScan.Found -> "找到 ${scan.saves.size} 个账号" to MaterialTheme.colorScheme.primary
        }
        Text(text, style = MaterialTheme.typography.labelLarge, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun SectionHeader(title: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun FoundSaveCard(save: FoundSave, upload: UploadState, canUpload: Boolean, exporting: Boolean, onExport: () -> Unit, onUpload: () -> Unit) {
    OutlinedCardBox {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            overlineContent = { Text("${save.server.label} · ${formatSize(save.player.size.toLong())}") },
            headlineContent = { Text(save.info.name ?: "（未命名）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                Column {
                    Text(save.info.accountId, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    when (upload) {
                        is UploadState.Done -> Text(
                            if (upload.changed) "已上传" else "云端已是最新",
                            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall,
                        )
                        is UploadState.Failed -> Text(upload.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        else -> Unit
                    }
                }
            },
            trailingContent = {
                when (upload) {
                    UploadState.Uploading -> CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    is UploadState.Done -> Icon(Icons.Outlined.CloudDone, contentDescription = "已上传", tint = MaterialTheme.colorScheme.primary)
                    else -> FilledTonalButton(onClick = onUpload, enabled = canUpload) {
                        Icon(
                            if (upload is UploadState.Failed) Icons.Outlined.ErrorOutline else Icons.Outlined.CloudUpload,
                            null, modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (upload is UploadState.Failed) "重试" else "上传")
                    }
                }
            },
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onExport, enabled = !exporting) { Text(if (exporting) "正在导出…" else "导出 JSON") }
            Spacer(Modifier.width(12.dp))
            Text("玩家数据备份", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun StoredSaveItem(save: StoredSave, onDelete: () -> Unit) {
    OutlinedCardBox {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            overlineContent = { Text("${serverLabel(save.server)} · ${formatSize(save.size)}") },
            headlineContent = { Text(save.accountId, fontFamily = FontFamily.Monospace) },
            supportingContent = {
                Text("更新于 ${formatTime(save.uploadedAt)}，最近同步 ${formatTime(save.checkedAt)}", style = MaterialTheme.typography.bodySmall)
            },
            trailingContent = {
                IconButton(onClick = onDelete) { Icon(Icons.Outlined.DeleteOutline, contentDescription = "删除") }
            },
        )
    }
}

@Composable
private fun OutlinedCardBox(content: @Composable () -> Unit) {
    androidx.compose.material3.OutlinedCard(modifier = Modifier.fillMaxWidth()) { content() }
}

@Composable
private fun ServerPickerDialog(kind: PickKind, onPick: (GameServer) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("这是哪个服的存档？") },
        text = {
            Column {
                Text(
                    when (kind) {
                        PickKind.FOLDER -> "复制出来的文件夹看不出来自哪个服，请先选择，然后选中那个账号文件夹（或它的上一层）。"
                        PickKind.FILES -> "请选择文件原来的服务器。可多选游戏存档文件、Box 导出的 JSON，或电脑取包工具生成的 zip。"
                    },
                )
                Spacer(Modifier.size(8.dp))
                HorizontalDivider()
                GameServer.entries.forEach { server ->
                    ListItem(
                        modifier = Modifier.padding(vertical = 2.dp),
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        headlineContent = { Text(server.label) },
                        supportingContent = { Text(server.regions) },
                        trailingContent = { TextButton(onClick = { onPick(server) }) { Text("选择") } },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun Footnote() {
    Text(
        "存档在手机上解密后，可上传或导出其中的玩家数据（_player），原样不做任何改动。导出的 JSON 无需登录，可通过「选择文件」重新导入 Box；它不是可直接恢复到游戏的完整存档。只读取游戏文件，不会修改或删除。\n\n开发灵感来自 @禁祀物tab，感谢。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
    )
}

private fun serverLabel(id: String) = GameServer.byId(id)?.label ?: id

private fun formatSize(bytes: Long): String = when {
    bytes >= 1 shl 20 -> "%.1f MB".format(bytes / 1048576.0)
    bytes >= 1 shl 10 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

private fun formatTime(millis: Long): String =
    if (millis <= 0) "—" else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(millis))
