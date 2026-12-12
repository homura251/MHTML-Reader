package com.example.mhtmllens

import android.animation.ValueAnimator
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
import androidx.compose.foundation.progressSemantics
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MediumExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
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
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.mhtmllens.browser.ArchiveWebView
import com.example.mhtmllens.model.ArchiveFormat
import com.example.mhtmllens.model.ArchiveItem
import com.example.mhtmllens.scanner.ArchiveScanner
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

    private val openTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(vm::scanTree)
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
                    onPickFolder = { openTree.launch(null) },
                    onRequestAllFiles = ::requestAllFilesAccess
                )
            }
        }

        intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data?.let(vm::addAndOpen)
        vm.scanIfReady()
    }

    override fun onResume() {
        super.onResume()
        vm.scanIfReady()
    }

    private fun requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            openTree.launch(null)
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

private enum class LibraryFilter { ALL, MHTML, HTML, NO_EXTENSION, NAMED }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MhtmlReaderApp(
    vm: MainViewModel,
    onPickFile: () -> Unit,
    onPickFolder: () -> Unit,
    onRequestAllFiles: () -> Unit
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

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
                snackbar = snackbar,
                onScan = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) vm::scanDownloads else onPickFolder,
                onPickFile = onPickFile,
                onPickFolder = onPickFolder,
                onRequestAllFiles = onRequestAllFiles,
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
    snackbar: SnackbarHostState,
    onScan: () -> Unit,
    onPickFile: () -> Unit,
    onPickFolder: () -> Unit,
    onRequestAllFiles: () -> Unit,
    onOpen: (ArchiveItem) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }

    val filterCounts = remember(ui.archives) {
        val noExtension = ui.archives.count { !it.hasExtension }
        val mhtml = ui.archives.count { it.format == ArchiveFormat.MHTML }
        listOf(
            LibraryFilter.ALL to "全部 ${ui.archives.size}",
            LibraryFilter.MHTML to "MHTML $mhtml",
            LibraryFilter.HTML to "HTML ${ui.archives.size - mhtml}",
            LibraryFilter.NO_EXTENSION to "无后缀 $noExtension",
            LibraryFilter.NAMED to "有后缀 ${ui.archives.size - noExtension}"
        )
    }
    val filtered = remember(ui.archives, query, filter) {
        val q = query.trim()
        ui.archives.filter { item ->
            val matchesFilter = when (filter) {
                LibraryFilter.ALL -> true
                LibraryFilter.MHTML -> item.format == ArchiveFormat.MHTML
                LibraryFilter.HTML -> item.format == ArchiveFormat.HTML
                LibraryFilter.NO_EXTENSION -> !item.hasExtension
                LibraryFilter.NAMED -> item.hasExtension
            }
            val matchesQuery = q.isBlank() ||
                item.title.contains(q, ignoreCase = true) ||
                item.displayName.contains(q, ignoreCase = true) ||
                item.sourceUrl.orEmpty().contains(q, ignoreCase = true)
            matchesFilter && matchesQuery
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (!ui.isScanning) {
                MediumExtendedFloatingActionButton(
                    onClick = if (ui.permissionRequired) onRequestAllFiles else onScan,
                    icon = { Icon(painterResource(R.drawable.ic_material_refresh), contentDescription = null) },
                    text = { Text("扫描") }
                )
            }
        },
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
            modifier = Modifier
                .fillMaxSize()
                .padding(inner),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = 12.dp,
                bottom = 104.dp
            ),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)
        ) {
            item(key = "summary") {
                SummaryCard(
                    modifier = Modifier.padding(bottom = 12.dp),
                    count = ui.archives.size,
                    checked = ui.filesChecked,
                    scanning = ui.isScanning,
                    scanProgress = ui.scanProgress,
                    permissionRequired = ui.permissionRequired,
                    onScan = onScan,
                    onPickFile = onPickFile,
                    onPickFolder = onPickFolder,
                    onRequestAllFiles = onRequestAllFiles
                )
            }

            item(key = "search") {
                Column(
                    modifier = Modifier.padding(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        leadingIcon = { Icon(painterResource(R.drawable.ic_material_search), contentDescription = null) },
                        trailingIcon = {
                            AnimatedVisibility(query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) {
                                    Icon(painterResource(R.drawable.ic_material_close), contentDescription = "清空搜索")
                                }
                            }
                        },
                        placeholder = { Text("搜索标题、文件名或来源") },
                        shape = MaterialTheme.shapes.extraLarge
                    )

                    FlowRow(
                        modifier = Modifier.selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        filterCounts.forEach { (value, label) ->
                            LibraryFilterButton(label, filter == value) { filter = value }
                        }
                    }
                }
            }

            if (filtered.isEmpty() && !ui.isScanning) {
                item(key = "empty") {
                    EmptyLibrary(
                        hasAny = ui.archives.isNotEmpty(),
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LibraryFilterButton(label: String, selected: Boolean, onClick: () -> Unit) {
    FilledTonalToggleButton(
        checked = selected,
        onCheckedChange = { if (it) onClick() }
    ) {
        Text(label)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun ScanProgressBar(progress: Float?) {
    val active = MaterialTheme.colorScheme.onPrimaryContainer
    val track = MaterialTheme.colorScheme.primary.copy(alpha = 0.36f)
    when {
        progress == null -> {
            // Directory enumeration has no denominator; don't imply any files are checked.
            Box(
                Modifier.fillMaxWidth().height(4.dp)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(track)
                    .progressSemantics()
            )
        }
        ValueAnimator.areAnimatorsEnabled() -> {
            val wavelength = WavyProgressIndicatorDefaults.LinearDeterminateWavelength
            // The native determinate indicator waves only its filled segment;
            // the Material track for the remaining segment stays straight.
            LinearWavyProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth(),
                color = active,
                trackColor = track,
                amplitude = { 0.65f },
                wavelength = wavelength,
                waveSpeed = wavelength / 2.5f
            )
        }
        else -> LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier.fillMaxWidth(),
            color = active,
            trackColor = track
        )
    }
}

@Composable
private fun SummaryCard(
    modifier: Modifier = Modifier,
    count: Int,
    checked: Int,
    scanning: Boolean,
    scanProgress: ArchiveScanner.Progress?,
    permissionRequired: Boolean,
    onScan: () -> Unit,
    onPickFile: () -> Unit,
    onPickFolder: () -> Unit,
    onRequestAllFiles: () -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(36.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 28.dp, bottomEnd = 20.dp, bottomStart = 28.dp))
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painterResource(R.drawable.ic_material_description),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (permissionRequired) "允许扫描 Downloads" else "$count 个离线网页",
                        style = if (permissionRequired) MaterialTheme.typography.headlineSmall
                            else MaterialTheme.typography.headlineLarge
                    )
                    Text(
                        if (permissionRequired) {
                            "Android 11+ 需要“所有文件访问”才能自动发现 Chrome 保存的无后缀网页。"
                        } else if (scanning) {
                            when {
                                scanProgress == null -> "正在读取文件夹"
                                scanProgress.isFinishing -> "正在整理结果"
                                else -> "正在检查文件 · ${scanProgress.checked} / ${scanProgress.total}"
                            }
                        } else if (checked > 0) {
                            "已检查 $checked 个文件；未变化文件使用本地索引，不重复读取内容。"
                        } else {
                            "支持 MHTML、HTML 和无后缀网页文件；结果会保存在本地索引。"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
                    )
                }
            }

            AnimatedVisibility(scanning) {
                ScanProgressBar(scanProgress?.fraction)
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (permissionRequired) {
                    Button(onClick = onRequestAllFiles, shapes = ButtonDefaults.shapes()) { Text("授权并扫描") }
                } else {
                    Button(onClick = onScan, enabled = !scanning, shapes = ButtonDefaults.shapes()) {
                        Icon(painterResource(R.drawable.ic_material_refresh), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (scanning) "正在扫描" else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "扫描 Downloads" else "选择文件夹扫描")
                    }
                }
                FilledTonalButton(onClick = onPickFile, shapes = ButtonDefaults.shapes()) { Text("打开文件") }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                TextButton(onClick = onPickFolder, enabled = !scanning) {
                    Icon(painterResource(R.drawable.ic_material_folder), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("选择文件夹扫描")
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

@Composable
private fun EmptyLibrary(hasAny: Boolean, onPickFile: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            if (hasAny) painterResource(R.drawable.ic_material_search) else painterResource(R.drawable.ic_material_folder),
            contentDescription = null,
            modifier = Modifier.size(42.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            if (hasAny) "没有匹配的网页" else "还没有发现离线网页",
            style = MaterialTheme.typography.titleMedium
        )
        Text(
            if (hasAny) "换个关键词或筛选条件。" else "可以扫描 Downloads，也可以直接打开 MHTML / HTML / 无后缀网页文件。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!hasAny) TextButton(onClick = onPickFile) { Text("打开一个文件") }
    }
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
                        IconButton(onClick = onBack) {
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
                                showSearch = it
                                if (!it) searchQuery = ""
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
                        onClose = {
                            showSearch = false
                            searchQuery = ""
                        }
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
            modifier = Modifier.weight(1f),
            singleLine = true,
            placeholder = { Text("在页面中查找") },
            leadingIcon = { Icon(painterResource(R.drawable.ic_material_search), contentDescription = null) },
            supportingText = if (query.isNotEmpty()) {
                { Text(if (total > 0) "$active / $total" else "没有匹配") }
            } else null,
            keyboardOptions = KeyboardOptions.Default,
            keyboardActions = KeyboardActions(onSearch = { onNext() }),
            shape = MaterialTheme.shapes.large
        )
        IconButton(onClick = onPrevious, enabled = query.isNotBlank()) {
            Icon(painterResource(R.drawable.ic_material_keyboard_arrow_up), contentDescription = "上一个")
        }
        IconButton(onClick = onNext, enabled = query.isNotBlank()) {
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
