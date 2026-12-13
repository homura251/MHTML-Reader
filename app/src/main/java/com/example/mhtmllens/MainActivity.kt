package com.example.mhtmllens

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.mhtmllens.browser.ArchiveWebView
import com.example.mhtmllens.model.ArchiveFormat
import com.example.mhtmllens.model.ArchiveItem
import com.example.mhtmllens.model.LibraryFilter
import com.example.mhtmllens.model.filterOptions
import com.example.mhtmllens.model.matching
import com.example.mhtmllens.model.emptyReason
import com.example.mhtmllens.core.designsystem.widget.AppLibraryEmpty
import com.example.mhtmllens.core.designsystem.widget.AppLibrarySearch
import com.example.mhtmllens.core.designsystem.widget.AppScanCard
import com.example.mhtmllens.core.designsystem.widget.AppFolderSheet
import com.example.mhtmllens.core.designsystem.widget.AppFullScanDialog
import com.example.mhtmllens.scanner.ScanScope
import com.example.mhtmllens.ui.theme.MhtmlReaderTheme
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::addAndOpen)
    }

    // Suggest an existing Downloads location, without requesting any new permission.
    // The system picker may ignore the hint or require a subfolder on Android 11+.
    private val downloadLocation: Uri
        get() = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download")

    private val openTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let { vm.addFolder(it, exclude = false) }
    }

    private val excludeTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let { vm.addFolder(it, exclude = true) }
    }

    private val manageFiles = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        vm.scanIfReady()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            MhtmlReaderTheme {
                MhtmlReaderApp(
                    vm = vm,
                    onPickFile = { openFile.launch(arrayOf("*/*")) },
                    onPickFolder = { openTree.launch(downloadLocation) },
                    onPickExclusion = { excludeTree.launch(downloadLocation) },
                    onRequestAllFiles = ::requestAllFilesAccess
                )
            }
        }

        intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data?.let(vm::openInitialUri)
        vm.scanIfReady()
    }

    override fun onResume() {
        super.onResume()
        vm.scanIfReady()
    }

    private fun requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            openTree.launch(downloadLocation)
            return
        }
        val appIntent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:$packageName")
        )
        runCatching { manageFiles.launch(appIntent) }
            .onFailure { manageFiles.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MhtmlReaderApp(
    vm: MainViewModel,
    onPickFile: () -> Unit,
    onPickFolder: () -> Unit,
    onPickExclusion: () -> Unit,
    onRequestAllFiles: () -> Unit
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var folders by rememberSaveable { mutableStateOf(false) }
    var confirmAll by rememberSaveable { mutableStateOf(false) }

    // These values outlive AnimatedContent's library subtree. Only a successful
    // change of search location, not a cancelled scan or a reader visit, resets them.
    val location = ui.scope to ui.activeFolder?.uri
    var query by rememberSaveable(location) { mutableStateOf("") }
    var filter by rememberSaveable(location) { mutableStateOf(LibraryFilter.ALL) }
    val listState = key(location) { rememberLazyListState() }
    LaunchedEffect(ui.ready, ui.archives.isEmpty()) {
        if (ui.ready && ui.archives.isEmpty()) {
            query = ""
            filter = LibraryFilter.ALL
        }
    }

    BackHandler(
        enabled = ui.selected == null && (ui.loadingId != null || ui.isScanning || ui.scope != ScanScope.DOWNLOADS)
    ) {
        when {
            ui.loadingId != null -> vm.closeArchive()
            ui.isScanning -> vm.cancelScan()
            else -> vm.showDownloads()
        }
    }

    if (folders) {
        AppFolderSheet(
            rules = ui.rules,
            results = if (ui.scope == ScanScope.ALL) ui.archives else emptyList(),
            openedFiles = ui.openedFiles,
            canReadStorage = ui.canReadStorage,
            onDismiss = { folders = false },
            onPickFolder = { folders = false; onPickFolder() },
            onPickExclusion = { folders = false; onPickExclusion() },
            onScan = { folder -> folders = false; vm.scan(ScanScope.FOLDERS, folder) },
            onRemove = vm::removeFolder,
            onExcludeLocal = { folder -> folders = false; vm.excludeLocalFolder(folder) },
            onOpen = { item -> folders = false; vm.open(item) }
        )
    }
    if (confirmAll) {
        AppFullScanDialog(
            canReadStorage = ui.canReadStorage,
            onDismiss = { confirmAll = false },
            onConfirm = { confirmAll = false; vm.scan(ScanScope.ALL) }
        )
    }

    LaunchedEffect(ui.error) {
        val message = ui.error ?: return@LaunchedEffect
        snackbar.showSnackbar(message)
        vm.clearError()
    }

    BackHandler(enabled = ui.selected != null) { vm.closeArchive() }

    val motion = MaterialTheme.motionScheme
    AnimatedContent(
        targetState = ui.selected,
        transitionSpec = {
            (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.96f)) togetherWith
                (fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.98f))
        },
        label = "library-reader"
    ) { selected ->
        if (selected == null) {
            LibraryScreen(
                ui = ui,
                listState = listState,
                query = query,
                filter = filter,
                onQuery = { query = it },
                onFilter = { filter = it },
                snackbar = snackbar,
                onScan = {
                    if (ui.canReadDownloads) vm.scan(ScanScope.DOWNLOADS) else onRequestAllFiles()
                },
                onAll = {
                    if (!ui.canReadStorage && ui.rules.included.isEmpty()) folders = true
                    else confirmAll = true
                },
                onPickFile = onPickFile,
                onManage = { folders = true },
                onCancel = vm::cancelScan,
                onOpen = vm::open
            )
        } else {
            ReaderScreen(
                loaded = selected,
                snackbar = snackbar,
                onBack = vm::closeArchive
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LibraryScreen(
    ui: AppUiState,
    listState: LazyListState,
    query: String,
    filter: LibraryFilter,
    onQuery: (String) -> Unit,
    onFilter: (LibraryFilter) -> Unit,
    snackbar: SnackbarHostState,
    onScan: () -> Unit,
    onAll: () -> Unit,
    onPickFile: () -> Unit,
    onManage: () -> Unit,
    onCancel: () -> Unit,
    onOpen: (ArchiveItem) -> Unit
) {
    val focus = LocalFocusManager.current
    val filterCounts = remember(ui.archives) { ui.archives.filterOptions() }
    val filtered = remember(ui.archives, query, filter) { ui.archives.matching(query, filter) }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                        Text(
                            "MHTML / HTML · 按内容识别",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { inner ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(inner),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = 12.dp,
                bottom = 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)
        ) {
            item(key = "summary") {
                AppScanCard(
                    count = ui.archives.size,
                    checked = ui.filesChecked,
                    scope = ui.pending ?: ui.scope,
                    downloadsExcluded = ui.downloadsExcluded,
                    folderName = if (ui.isScanning) null else ui.activeFolder?.label,
                    ready = ui.ready,
                    canReadStorage = ui.canReadStorage,
                    canReadDownloads = ui.canReadDownloads,
                    scanning = ui.isScanning,
                    progress = ui.scanProgress,
                    onDownloads = onScan,
                    onAll = onAll,
                    onManage = onManage,
                    onPickFile = onPickFile,
                    onCancel = onCancel
                )
            }

            if (ui.archives.isNotEmpty()) {
                item(key = "search") {
                    AppLibrarySearch(
                        query = query,
                        selectedFilter = filter,
                        options = filterCounts,
                        onQuery = onQuery,
                        onFilter = onFilter
                    )
                }
            }

            if (filtered.isEmpty() && ui.ready && !ui.isScanning) {
                item(key = "empty") {
                    AppLibraryEmpty(
                        reason = emptyReason(
                            ui.archives.isNotEmpty(), ui.scope, ui.canReadDownloads, ui.downloadsExcluded
                        ),
                        onReset = {
                            focus.clearFocus()
                            onQuery("")
                            onFilter(LibraryFilter.ALL)
                        },
                        onManage = onManage,
                        onPickFile = onPickFile
                    )
                }
            } else {
                itemsIndexed(filtered, key = { _, item -> item.id }) { index, item ->
                    ArchiveRow(
                        modifier = Modifier.animateItem(),
                        index = index,
                        count = filtered.size,
                        item = item,
                        loading = ui.loadingId == item.id,
                        onClick = { onOpen(item) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun ArchiveRow(
    modifier: Modifier,
    index: Int,
    count: Int,
    item: ArchiveItem,
    loading: Boolean,
    onClick: () -> Unit
) {
    SegmentedListItem(
        onClick = onClick,
        enabled = !loading,
        modifier = modifier.fillMaxWidth(),
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        leadingContent = {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        if (item.hasExtension) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.tertiaryContainer
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (loading) {
                    LoadingIndicator(modifier = Modifier.size(32.dp))
                } else {
                    Icon(
                        painterResource(R.drawable.ic_material_description),
                        contentDescription = null,
                        tint = if (item.hasExtension) MaterialTheme.colorScheme.onSecondaryContainer
                            else MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                item.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            val secondary = sourceHost(item.sourceUrl) ?: item.displayName
            Text(
                secondary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                StatusPill(
                    when (item.format) {
                        ArchiveFormat.MHTML -> if (item.hasExtension) "MHTML" else "MHTML · 无后缀"
                        ArchiveFormat.HTML -> if (item.hasExtension) "HTML" else "HTML · 无后缀"
                    }
                )
                Text(
                    "${formatBytes(item.sizeBytes)} · ${formatDate(item.modifiedMillis)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun StatusPill(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 7.dp, vertical = 3.dp)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderScreen(
    loaded: LoadedArchive,
    snackbar: SnackbarHostState,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val archive = loaded.archive
    var showSearch by rememberSaveable(loaded.item.id) { mutableStateOf(false) }
    var searchQuery by rememberSaveable(loaded.item.id) { mutableStateOf("") }
    var findStep by rememberSaveable(loaded.item.id) { mutableIntStateOf(0) }
    var findForward by rememberSaveable(loaded.item.id) { mutableStateOf(true) }
    var activeMatch by remember { mutableIntStateOf(0) }
    var matchCount by remember { mutableIntStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    var charsetOverride by rememberSaveable(loaded.item.id) { mutableStateOf<String?>(null) }
    var scriptsEnabled by rememberSaveable(loaded.item.id) { mutableStateOf(false) }
    var blockedUrl by remember { mutableStateOf<String?>(null) }
    val focus = LocalFocusManager.current
    val closeSearch: () -> Unit = {
        focus.clearFocus()
        showSearch = false
        searchQuery = ""
        activeMatch = 0
        matchCount = 0
    }
    BackHandler(enabled = showSearch && !showSettings, onBack = closeSearch)

    LaunchedEffect(blockedUrl) {
        val url = blockedUrl ?: return@LaunchedEffect
        val uri = runCatching { Uri.parse(url) }.getOrNull()
        val canOpenExternally = uri?.scheme.equals("http", ignoreCase = true) ||
            uri?.scheme.equals("https", ignoreCase = true)
        val result = snackbar.showSnackbar(
            message = if (canOpenExternally) "这个链接不在离线存档中" else "已拦截存档中的外部协议链接",
            actionLabel = if (canOpenExternally) "浏览器打开" else null,
            withDismissAction = true
        )
        if (canOpenExternally && result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        }
        blockedUrl = null
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Column {
                CenterAlignedTopAppBar(
                    navigationIcon = {
                        IconButton(onClick = if (showSearch) closeSearch else onBack) {
                            Icon(painterResource(R.drawable.ic_material_arrow_back), contentDescription = "返回")
                        }
                    },
                    title = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                archive.title,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                sourceHost(archive.rootUrl) ?: if (loaded.item.format == ArchiveFormat.HTML) "离线 HTML" else "离线 MHTML",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    actions = {
                        FilledTonalIconToggleButton(
                            checked = showSearch,
                            onCheckedChange = {
                                if (it) showSearch = true else closeSearch()
                            }
                        ) {
                            Icon(painterResource(R.drawable.ic_material_search), contentDescription = "页内搜索")
                        }
                        FilledTonalIconButton(onClick = { showSettings = true }) {
                            Icon(painterResource(R.drawable.ic_material_settings), contentDescription = "阅读设置")
                        }
                    }
                )

                AnimatedVisibility(showSearch) {
                    PageSearchBar(
                        query = searchQuery,
                        active = activeMatch,
                        total = matchCount,
                        onQuery = { searchQuery = it },
                        onPrevious = {
                            findForward = false
                            findStep++
                        },
                        onNext = {
                            findForward = true
                            findStep++
                        },
                        onClose = closeSearch
                    )
                }
            }
        },
        bottomBar = {
            ReaderStatusBar(
                charset = charsetOverride ?: archive.rootCharset,
                auto = charsetOverride == null,
                scriptsEnabled = scriptsEnabled,
                onSettings = { showSettings = true }
            )
        }
    ) { inner ->
        ArchiveWebView(
            archive = archive,
            modifier = Modifier
                .fillMaxSize()
                .padding(inner),
            charsetOverride = charsetOverride,
            javaScriptEnabled = scriptsEnabled,
            searchQuery = searchQuery,
            findStep = findStep,
            findForward = findForward,
            onFindResult = { active, total ->
                activeMatch = if (total > 0) active + 1 else 0
                matchCount = total
            },
            onBlockedLink = { blockedUrl = it }
        )
    }

    if (showSettings) {
        ReaderSettingsSheet(
            detectedCharset = archive.rootCharset,
            selectedCharset = charsetOverride,
            scriptsEnabled = scriptsEnabled,
            onCharset = { charsetOverride = it },
            onScripts = { scriptsEnabled = it },
            onDismiss = { showSettings = false }
        )
    }
}

@Composable
private fun PageSearchBar(
    query: String,
    active: Int,
    total: Int,
    onQuery: (String) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    val canMove = query.isNotBlank() && total > 0
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(start = 12.dp, end = 8.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.weight(1f).focusRequester(focusRequester),
            singleLine = true,
            placeholder = { Text("在页面中查找") },
            leadingIcon = { Icon(painterResource(R.drawable.ic_material_search), contentDescription = null) },
            supportingText = if (query.isNotEmpty()) {
                { Text(if (total > 0) "$active / $total" else "没有匹配") }
            } else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { if (canMove) onNext() }),
            shape = MaterialTheme.shapes.large
        )
        IconButton(onClick = onPrevious, enabled = canMove) {
            Icon(painterResource(R.drawable.ic_material_keyboard_arrow_up), contentDescription = "上一个")
        }
        IconButton(onClick = onNext, enabled = canMove) {
            Icon(painterResource(R.drawable.ic_material_keyboard_arrow_down), contentDescription = "下一个")
        }
        IconButton(onClick = onClose) {
            Icon(painterResource(R.drawable.ic_material_close), contentDescription = "关闭")
        }
    }
}

@Composable
private fun ReaderStatusBar(
    charset: String,
    auto: Boolean,
    scriptsEnabled: Boolean,
    onSettings: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(painterResource(R.drawable.ic_material_lock), contentDescription = null, modifier = Modifier.size(16.dp))
        Text(
            "离线",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.weight(1f))
        AssistChip(
            onClick = onSettings,
            label = { Text((if (auto) "自动 · " else "") + charset.uppercase(Locale.ROOT)) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_material_text_fields), contentDescription = null, modifier = Modifier.size(16.dp)) }
        )
        AssistChip(
            onClick = onSettings,
            label = { Text(if (scriptsEnabled) "脚本开" else "脚本关") },
            leadingIcon = { Icon(painterResource(R.drawable.ic_material_code), contentDescription = null, modifier = Modifier.size(16.dp)) }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ReaderSettingsSheet(
    detectedCharset: String,
    selectedCharset: String?,
    scriptsEnabled: Boolean,
    onCharset: (String?) -> Unit,
    onScripts: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf(
        null to "自动检测 · $detectedCharset",
        "UTF-8" to "UTF-8",
        "GB18030" to "GB18030 / GBK",
        "Big5" to "Big5",
        "Shift_JIS" to "Shift_JIS",
        "EUC-KR" to "EUC-KR",
        "windows-1252" to "Windows-1252"
    )

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("阅读设置", style = MaterialTheme.typography.headlineSmall)
            Text(
                "自动模式按 MIME charset → BOM → HTML meta → 严格 UTF-8 的顺序判断；打开后统一重编码为 UTF-8 再交给 WebView。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider()
            Text("字符编码", style = MaterialTheme.typography.titleMedium)
            Column(
                modifier = Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)
            ) {
                options.forEachIndexed { index, (value, label) ->
                    val selected = selectedCharset == value
                    SegmentedListItem(
                        selected = selected,
                        onClick = { onCharset(value) },
                        shapes = ListItemDefaults.segmentedShapes(index = index, count = options.size),
                        modifier = Modifier.fillMaxWidth(),
                        leadingContent = {
                            Icon(
                                if (selected) painterResource(R.drawable.ic_material_check) else painterResource(R.drawable.ic_material_language),
                                contentDescription = null
                            )
                        }
                    ) {
                        Text(label)
                    }
                }
            }

            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("允许存档脚本", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "默认关闭。显示不完整时可尝试开启；未存入文件的图片、字体、子页面或懒加载内容不能补回，外部网络请求仍会被拦截。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = scriptsEnabled, onCheckedChange = onScripts)
            }
        }
    }
}

private fun sourceHost(url: String?): String? = runCatching {
    url?.let { Uri.parse(it).host ?: it.substringBefore('/').takeIf(String::isNotBlank) }
}.getOrNull()

private fun formatDate(millis: Long): String {
    if (millis <= 0L) return "未知时间"
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
}

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f MB", bytes / 1024.0 / 1024.0)
    else -> String.format(Locale.getDefault(), "%.1f GB", bytes / 1024.0 / 1024.0 / 1024.0)
}
