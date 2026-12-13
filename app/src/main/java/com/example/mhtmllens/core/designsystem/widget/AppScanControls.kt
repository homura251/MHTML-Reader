@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)

package com.example.mhtmllens.core.designsystem.widget

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.example.mhtmllens.R
import com.example.mhtmllens.core.designsystem.motion.ScanMotion
import com.example.mhtmllens.core.designsystem.rules.FolderRules
import com.example.mhtmllens.core.designsystem.theme.AppSpacing
import com.example.mhtmllens.model.ArchiveItem
import com.example.mhtmllens.scanner.ArchiveScanner
import com.example.mhtmllens.scanner.ScanFolder
import com.example.mhtmllens.scanner.ScanRules


@Composable
internal fun AppDirectoryBar(
    title: String,
    canGoUp: Boolean,
    showSearch: Boolean,
    scroll: TopAppBarScrollBehavior,
    onUp: () -> Unit,
    onSearch: (() -> Unit)?,
    onRefresh: (() -> Unit)?,
    onManage: () -> Unit
) {
    LargeFlexibleTopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            if (canGoUp) IconButton(onClick = onUp) {
                Icon(painterResource(R.drawable.ic_material_arrow_back), "返回上一级")
            }
        },
        actions = {
            if (onSearch != null) IconButton(onClick = onSearch) {
                if (showSearch) Icon(painterResource(R.drawable.ic_material_close), "关闭搜索")
                else Icon(painterResource(R.drawable.ic_material_search), "搜索网页")
            }
            if (onRefresh != null) IconButton(onClick = onRefresh) {
                Icon(painterResource(R.drawable.ic_material_refresh), "刷新当前目录")
            }
            IconButton(onClick = onManage) {
                Icon(painterResource(R.drawable.ic_material_settings), "管理文件夹")
            }
        },
        scrollBehavior = scroll
    )
}

@Composable
internal fun AppFolderItem(
    index: Int,
    count: Int,
    title: String,
    location: String?,
    onEnter: () -> Unit,
    onExclude: () -> Unit
) {
    SegmentedListItem(
        onClick = onEnter,
        modifier = Modifier.fillMaxWidth(),
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        leadingContent = {
            Box(
                modifier = Modifier.size(FolderRules.minimumTouch)
                    .clip(MaterialTheme.shapes.large)
                    .background(MaterialTheme.colorScheme.tertiaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painterResource(R.drawable.ic_material_folder), "文件夹",
                    tint = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
        },
        supportingContent = if (location == null) null else {
            { Text(location, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        },
        trailingContent = {
            IconButton(onClick = onExclude) {
                Icon(painterResource(R.drawable.ic_material_close), "排除：${location ?: title}")
            }
        }
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun AppDirectoryStatus(
    folderCount: Int,
    pageCount: Int,
    checked: Int,
    showingAll: Boolean,
    scanning: Boolean,
    progress: ArchiveScanner.Progress?,
    onAll: () -> Unit,
    onCancel: () -> Unit
) {
    val detail = when {
        !scanning -> "已检查 $checked 个文件"
        progress == null -> "正在读取文件夹"
        progress.isFinishing -> "正在整理结果"
        else -> "正在检查文件 · ${progress.checked} / ${progress.total}"
    }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(bottom = AppSpacing.small),
        color = if (scanning) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(FolderRules.groupRadius)
    ) {
        Column(Modifier.padding(horizontal = AppSpacing.gutter, vertical = AppSpacing.medium)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (showingAll) "已找到 $pageCount 个网页" else "文件夹 $folderCount · 本层网页 $pageCount",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMediumEmphasized
                )
                TextButton(onClick = if (scanning) onCancel else onAll) {
                    Text(if (scanning) "取消扫描" else "扫描全部")
                }
            }
            Text(detail, style = MaterialTheme.typography.bodyMedium)
            if (scanning) {
                Spacer(Modifier.height(AppSpacing.small))
                ScanProgressBar(progress?.fraction)
            }
        }
    }
}

@Composable
internal fun AppDirectoryIssue(message: String, onRetry: () -> Unit, onManage: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = AppSpacing.medium)) {
        Text(message, style = MaterialTheme.typography.bodyLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.small)) {
            FilledTonalButton(onClick = onRetry, shapes = ButtonDefaults.shapes()) { Text("重试") }
            TextButton(onClick = onManage) { Text("管理文件夹") }
        }
    }
}

@Composable
internal fun AppChooseSource(
    hasLocations: Boolean,
    onRequestAllFiles: () -> Unit,
    onPickFolder: () -> Unit,
    onPickFile: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = AppSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.small)
    ) {
        Text(
            if (hasLocations) "选择其他来源" else "选择网页来源",
            style = MaterialTheme.typography.titleMediumEmphasized
        )
        Text(
            "可以只授权一个文件夹，不必开启所有文件访问。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.small)) {
            FilledTonalButton(onClick = onPickFolder, shapes = ButtonDefaults.shapes()) { Text("选择文件夹") }
            TextButton(onClick = onPickFile) { Text("打开文件") }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                TextButton(onClick = onRequestAllFiles) { Text("设置所有文件访问") }
            }
        }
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
                Modifier.fillMaxWidth().height(AppSpacing.compact)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(track)
                    .progressSemantics()
            )
        }
        ScanMotion.animate -> {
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
internal fun AppFolderSheet(
    rules: ScanRules,
    openedFiles: List<ArchiveItem>,
    canReadStorage: Boolean,
    onDismiss: () -> Unit,
    onPickFolder: () -> Unit,
    onPickExclusion: () -> Unit,
    onPickFile: () -> Unit,
    onEnter: (ScanFolder) -> Unit,
    onRemove: (ScanFolder, Boolean) -> Unit,
    onOpen: (ArchiveItem) -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        LazyColumn(
            contentPadding = PaddingValues(horizontal = AppSpacing.gutter, vertical = AppSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.compact),
            modifier = Modifier.navigationBarsPadding()
        ) {
            item {
                Text("管理文件夹", style = MaterialTheme.typography.headlineSmallEmphasized)
                Spacer(Modifier.height(AppSpacing.small))
                Text(
                    if (canReadStorage) "扫描全部会搜索可访问的共享存储和所选文件夹。"
                    else "当前只能扫描已授权文件夹。也可以直接打开一个文件。",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "排除优先，包含所有子文件夹。移除或排除不会删除原文件。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(AppSpacing.medium))
                ButtonGroup(
                    overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }
                ) {
                    clickableItem(onClick = onPickFolder, label = "添加文件夹")
                    clickableItem(onClick = onPickExclusion, label = "排除文件夹")
                }
                TextButton(onClick = onPickFile) { Text("打开文件") }
            }

            if (rules.included.isNotEmpty()) {
                item { SectionTitle("已添加 · ${rules.included.size}") }
                itemsIndexed(rules.included, key = { _, f -> "in:" + f.uri }) { index, folder ->
                    FolderRow(
                        index, rules.included.size, folder.localPath ?: folder.label, "移除",
                        { onRemove(folder, false) }, { onEnter(folder) }
                    )
                }
            }
            if (rules.excluded.isNotEmpty()) {
                item { SectionTitle("已排除 · ${rules.excluded.size}") }
                itemsIndexed(rules.excluded, key = { _, f -> "out:" + f.uri }) { index, folder ->
                    FolderRow(index, rules.excluded.size, folder.localPath ?: folder.label, "取消排除", { onRemove(folder, true) })
                }
            }
            if (openedFiles.isNotEmpty()) {
                item { SectionTitle("单独打开过的文件") }
                itemsIndexed(openedFiles) { index, item ->
                    FolderRow(index, openedFiles.size, item.displayName, "打开", { onOpen(item) })
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        title,
        modifier = Modifier.padding(top = AppSpacing.large, bottom = AppSpacing.small),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary
    )
}

@Composable
private fun FolderRow(
    index: Int,
    count: Int,
    label: String,
    action: String,
    onAction: () -> Unit,
    onEnter: (() -> Unit)? = null
) {
    val top = if (index == 0) FolderRules.groupRadius else FolderRules.innerRadius
    val bottom = if (index == count - 1) FolderRules.groupRadius else FolderRules.innerRadius
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
    ) {
        Column(Modifier.padding(horizontal = AppSpacing.medium, vertical = AppSpacing.small)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.small)) {
                if (onEnter != null) {
                    TextButton(
                        onClick = onEnter,
                        modifier = Modifier.heightIn(min = FolderRules.minimumTouch)
                            .semantics { contentDescription = "打开：${label.substringAfterLast('/')}" }
                    ) {
                        Text("打开")
                    }
                }
                TextButton(
                    onClick = onAction,
                    modifier = Modifier.heightIn(min = FolderRules.minimumTouch)
                        .semantics { contentDescription = "$action：${label.substringAfterLast('/')}" }
                ) {
                    Text(action)
                }
            }
        }
    }
}

@Composable
fun AppFullScanDialog(
    canReadStorage: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("扫描全部网页？") },
        text = {
            Text(
                if (canReadStorage) "搜索所有可访问的共享存储和已授权文件夹，包括子文件夹。跳过已排除的位置。首次扫描可能较久，可随时取消。"
                else "目前只能搜索已授权文件夹及其子文件夹。会跳过已排除的位置。"
            )
        },
        confirmButton = { Button(onClick = onConfirm, shapes = ButtonDefaults.shapes()) { Text("开始扫描") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
