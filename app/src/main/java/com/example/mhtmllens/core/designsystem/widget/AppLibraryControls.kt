@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.example.mhtmllens.core.designsystem.widget

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import com.example.mhtmllens.R
import com.example.mhtmllens.core.designsystem.rules.FolderRules
import com.example.mhtmllens.core.designsystem.theme.AppSpacing
import com.example.mhtmllens.model.EmptyReason
import com.example.mhtmllens.model.LibraryFilter

/** The same five single-choice filters stay available without displacing the first document. */
@Composable
internal fun AppLibrarySearch(
    query: String,
    selectedFilter: LibraryFilter,
    options: Map<LibraryFilter, String>,
    onQuery: (String) -> Unit,
    onFilter: (LibraryFilter) -> Unit
) {
    val focus = LocalFocusManager.current
    val search: @Composable (Modifier) -> Unit = { modifier ->
        OutlinedTextField(
            value = query,
            onValueChange = onQuery,
            modifier = modifier,
            singleLine = true,
            label = { Text("搜索网页") },
            placeholder = { Text("标题、文件名或来源", maxLines = 1) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_material_search), contentDescription = null) },
            trailingIcon = if (query.isEmpty()) null else {
                {
                    IconButton(onClick = { onQuery("") }) {
                        Icon(painterResource(R.drawable.ic_material_close), contentDescription = "清空搜索")
                    }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            shape = MaterialTheme.shapes.extraLarge
        )
    }
    val filter: @Composable () -> Unit = {
        var expanded by remember { mutableStateOf(false) }
        Box {
            FilledTonalButton(
                onClick = { focus.clearFocus(); expanded = true },
                modifier = Modifier.heightIn(min = FolderRules.minimumTouch)
                    .semantics { contentDescription = "筛选网页，当前：${options.getValue(selectedFilter)}" },
                shapes = ButtonDefaults.shapes()
            ) {
                Text(options.getValue(selectedFilter))
                Icon(painterResource(R.drawable.ic_material_keyboard_arrow_down), contentDescription = null)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { (value, label) ->
                    DropdownMenuItem(
                        text = { Text(label) },
                        onClick = { expanded = false; onFilter(value) },
                        modifier = Modifier.semantics { selected = selectedFilter == value },
                        trailingIcon = if (selectedFilter != value) null else {
                            { Icon(painterResource(R.drawable.ic_material_check), contentDescription = null) }
                        }
                    )
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = AppSpacing.medium)) {
        if (maxWidth / LocalDensity.current.fontScale < FolderRules.searchRowWidth) {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.small)) {
                search(Modifier.fillMaxWidth())
                filter()
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.small)
            ) {
                search(Modifier.weight(1f))
                filter()
            }
        }
    }
}

@Composable
internal fun AppLibraryEmpty(
    reason: EmptyReason,
    onReset: () -> Unit,
    onManage: () -> Unit,
    onPickFile: () -> Unit
) {
    val (title, detail) = when (reason) {
        EmptyReason.NO_MATCH -> "没有匹配的网页" to "可以换个关键词，或清除搜索和筛选。"
        EmptyReason.NEEDS_ACCESS -> "选择网页来源" to "可以只授权一个文件夹，不必开启所有文件访问。"
        EmptyReason.DOWNLOADS_EXCLUDED -> "Downloads 已排除" to "在管理文件夹里取消排除，再扫描即可。原文件未删除。"
        EmptyReason.DOWNLOADS -> "还没有发现离线网页" to "这里只显示 Downloads 本层。网页在子文件夹里？可添加文件夹或扫描全部。"
        EmptyReason.FOLDERS -> "所选文件夹中没有网页" to "请检查添加和排除的文件夹，或重新授权。"
        EmptyReason.ALL -> "可访问范围内没有网页" to "可以检查排除规则，或为其他文件夹授权。"
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = AppSpacing.large),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppSpacing.small)
    ) {
        Text(
            title,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleMediumEmphasized
        )
        Text(
            detail, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        when (reason) {
            EmptyReason.NO_MATCH -> FilledTonalButton(onClick = onReset, shapes = ButtonDefaults.shapes()) {
                Text("清除搜索和筛选")
            }
            EmptyReason.DOWNLOADS -> TextButton(onClick = onPickFile) { Text("打开一个文件") }
            else -> TextButton(onClick = onManage) { Text("查看文件夹设置") }
        }
    }
}
