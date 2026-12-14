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
import androidx.compose.runtime.remember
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
import com.example.mhtmllens.model.ArchiveAccess
import com.example.mhtmllens.model.ArchiveItem
import com.example.mhtmllens.scanner.ArchiveScanner
import com.example.mhtmllens.scanner.ScanFolder
import com.example.mhtmllens.scanner.ScanRules
import com.example.mhtmllens.scanner.ScanScope

@Composable
fun AppScanCard(
    count: Int,
    checked: Int,
    scope: ScanScope,
    downloadsExcluded: Boolean,
    folderName: String?,
    ready: Boolean,
    canReadStorage: Boolean,
    canReadDownloads: Boolean,
    scanning: Boolean,
    progress: ArchiveScanner.Progress?,
    onDownloads: () -> Unit,
    onAll: () -> Unit,
    onManage: () -> Unit,
    onPickFile: () -> Unit,
    onCancel: () -> Unit
) {
    val location = when (scope) {
        ScanScope.DOWNLOADS -> "Downloads · 仅本层"
        ScanScope.FOLDERS -> "所选文件夹 · 含子文件夹"
        ScanScope.ALL -> if (canReadStorage) "全部网页 · 共享存储和已授权文件夹" else "全部网页 · 仅已授权文件夹"
    }
    val broadAccessSetting = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R
    val detail = when {
        !ready -> "正在准备书库"
        scanning && progress == null -> "正在读取文件夹"
        scanning && progress != null && progress.isFinishing -> "正在整理结果"
        scanning && progress != null -> "正在检查文件 · ${progress.checked} / ${progress.total}"
        scope == ScanScope.DOWNLOADS && downloadsExcluded -> "已排除本目录，扫描时会跳过。"
        scope == ScanScope.DOWNLOADS && !canReadDownloads ->
            if (count > 0) "当前显示缓存。请重新授权，或选择其他文件夹。"
            else "可以只授权一个文件夹，或直接打开网页文件。"
        checked > 0 -> "已检查 $checked 个文件"
        else -> "支持 HTML、MHTML 和无后缀网页"
    }
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = AppSpacing.medium),
        shape = RoundedCornerShape(FolderRules.groupRadius),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(
            Modifier.padding(horizontal = AppSpacing.gutter, vertical = AppSpacing.large),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.small)
        ) {
            Text(location, style = MaterialTheme.typography.labelLarge)
            if (folderName != null) Text(
                folderName, style = MaterialTheme.typography.bodyMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            Text(
                when {
                    !ready -> "正在加载"
                    scanning && count > 0 -> "上次结果：$count 个网页"
                    scanning -> "正在扫描"
                    else -> "$count 个离线网页"
                },
                style = MaterialTheme.typography.headlineSmallEmphasized
            )
            Text(detail, style = MaterialTheme.typography.bodyMedium)
            if (scanning) {
                ScanProgressBar(progress?.fraction)
                TextButton(onClick = onCancel) { Text("取消扫描") }
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.small),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.compact)
                ) {
                    Button(
                        onClick = if (downloadsExcluded) onManage else onDownloads,
                        enabled = ready, shapes = ButtonDefaults.shapes()
                    ) {
                        Text(
                            when {
                                downloadsExcluded -> "查看排除规则"
                                canReadDownloads -> "扫描 Downloads"
                                broadAccessSetting -> "设置所有文件访问"
                                else -> "选择下载目录"
                            }
                        )
                    }
                    FilledTonalButton(onClick = onAll, enabled = ready, shapes = ButtonDefaults.shapes()) {
                        Text("扫描全部")
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.small)) {
                    TextButton(onClick = onManage, enabled = ready) {
                        Icon(
                            painterResource(R.drawable.ic_material_folder),
                            contentDescription = null,
                            modifier = Modifier.size(FolderRules.iconSize)
                        )
                        Spacer(Modifier.width(AppSpacing.small))
                        Text("管理文件夹")
                    }
                    TextButton(onClick = onPickFile) { Text("打开文件") }
                }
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
fun AppFolderSheet(
    rules: ScanRules,
    results: List<ArchiveItem>,
    openedFiles: List<ArchiveItem>,
    canReadStorage: Boolean,
    onDismiss: () -> Unit,
    onPickFolder: () -> Unit,
    onPickExclusion: () -> Unit,
    onScan: (ScanFolder?) -> Unit,
    onRemove: (ScanFolder, Boolean) -> Unit,
    onExcludeLocal: (ScanFolder) -> Unit,
    onOpen: (ArchiveItem) -> Unit
) {
    val parents = remember(results) {
        results.asSequence().filter { it.access == ArchiveAccess.FILE }
            .mapNotNull { it.file.parentFile }
            .distinctBy { it.absolutePath }
            .sortedBy { it.absolutePath }
            .map { ScanFolder(android.net.Uri.fromFile(it).toString(), it.absolutePath, it.absolutePath) }
            .toList()
    }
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
            }

            if (rules.included.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("已添加 · ${rules.included.size}", style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = { onScan(null) }) { Text("扫描已选") }
                    }
                }
                itemsIndexed(rules.included) { index, folder ->
                    FolderRow(index, rules.included.size, folder.label, "移除", { onRemove(folder, false) }, { onScan(folder) })
                }
            }

            if (rules.excluded.isNotEmpty()) {
                item { SectionTitle("已排除 · ${rules.excluded.size}") }
                itemsIndexed(rules.excluded) { index, folder ->
                    FolderRow(index, rules.excluded.size, folder.label, "取消排除", { onRemove(folder, true) })
                }
            }
            if (parents.isNotEmpty()) {
                item { SectionTitle("从扫描结果排除") }
                itemsIndexed(parents) { index, folder ->
                    FolderRow(index, parents.size, folder.label, "排除", { onExcludeLocal(folder) })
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
    onScan: (() -> Unit)? = null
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
                if (onScan != null) {
                    TextButton(
                        onClick = onScan,
                        modifier = Modifier.heightIn(min = FolderRules.minimumTouch)
                            .semantics { contentDescription = "扫描此文件夹：$label" }
                    ) {
                        Text("扫描此文件夹")
                    }
                }
                TextButton(
                    onClick = onAction,
                    modifier = Modifier.heightIn(min = FolderRules.minimumTouch)
                        .semantics { contentDescription = "$action：$label" }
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
