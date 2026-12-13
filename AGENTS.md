# AGENTS.md — Android M3 Expressive (Compose Material3 1.5.0+) 开发铁律

> **最高指令**：所有 UI 开发严格按 **1.统一基础主题 ➔ 2.定义组件规则 ➔ 3.添加表达性动效 ➔ 4.集中封装组件** 顺序执行。
> **业务页面 (`feature/*`) 只允许组合 Widget，严禁写任何样式、形状或动效代码！**

---

## 一、 目录分层与职责边界

```text
core/designsystem/
├── theme/   # [阶段 1] 基础主题：MaterialExpressiveTheme, Color, Emphasized Typography, Shapes, Spacing
├── rules/   # [阶段 2] 组件规则：同心圆角、尺寸契约、M3E 组件选型基准
├── motion/  # [阶段 3] 表达性动效：Spatial/Effects 物理弹簧封装、MaterialShapes 形变 (Morph)
└── widget/  # [阶段 4] 封装组件：对外暴露 App* 组件（内聚样式与动效，仅暴露语义化业务参数）
feature/*/ui/# [业务层] 仅绑定 UiState 并组合 App* Widget，零样式、零动效
```

---

## 二、 四步开发规范

### 1. 先统一基础主题 (`core/designsystem/theme`)
- **唯一根入口**：必须使用 `MaterialExpressiveTheme(motionScheme = MotionScheme.expressive())`。
- **色彩层级**：使用 `surfaceContainerLowest` ~ `surfaceContainerHighest` 区分容器层级，禁手写阴影造层级；高亮操作用 `primaryFixed` / `tertiaryContainer`。
- **强调字阶 (Emphasized Typography)**：使用 M3E 新增的 15 个 `*Emphasized` 字阶（如 `titleMediumEmphasized`、`labelLargeEmphasized`）。仅提升字重不改字号/行高；**单张卡片/区域最多使用 1 处 Emphasized 字阶**。
- **形状与间距**：使用扩展圆角（`largeIncreased=20.dp`, `extraLargeIncreased=32.dp`, `extraExtraLarge=48.dp`, `full`）及 `MaterialShapes`（35 种预设几何图形，`.toShape()` 转换）；间距统一走 `AppSpacing.*`。

### 2. 再定义组件规则 (`core/designsystem/rules`)
- **强制采用 M3E 新组件**：
  - 连贯按钮组：用 `ButtonGroup`（自带按压宽度膨胀反馈，上限 3~5 项），**禁用已废弃的 `SegmentedButton`**。
  - 复合/切换按钮：用 `SplitButtonLayout`、`ToggleButton`（通过 `ButtonDefaults.shapes(shape, pressedShape, checkedShape)` 定义状态形变）。
  - 导航与工具栏：用 `HorizontalFloatingToolbar` / `VerticalFloatingToolbar`、`FloatingActionButtonMenu`、`LargeFlexibleTopAppBar`。
  - 加载与进度：短等待用多边形形变 `LoadingIndicator` / `ContainedLoadingIndicator`；长任务用波浪条 `LinearWavyProgressIndicator` / `CircularWavyProgressIndicator`。
  - 分段列表：首尾项大圆角 (`24.dp`)、中间项小圆角 (`4.dp`)、选中态变胶囊形 (`CircleShape`)。
- **同心圆角公式**：嵌套容器必须遵循 `InnerRadius = max(0.dp, OuterRadius - Padding)`。
- **图标与触控**：禁用旧版 `material-icons-*`，统一用 **Material Symbols**；交互热区 `>= 48.dp × 48.dp`。

### 3. 最后添加表达性动效 (`core/designsystem/motion`)
- **禁用 `tween()` 与自定义曲线**：所有动画必须从 `MaterialTheme.motionScheme` 取物理弹簧，并**严格分离空间与效果弹簧**：
  - **Spatial 空间弹簧**（`fast/default/slowSpatialSpec()`）：欠阻尼（有物理回弹/过冲），**仅用于**位移、缩放、尺寸、圆角及多边形形变 (`Morph`)。
  - **Effects 效果弹簧**（`fast/default/slowEffectsSpec()`）：临界阻尼（绝无过冲），**必须用于**颜色、透明度 (`alpha`)、阴影（防止过冲导致 `alpha > 1.0` 闪烁）。
- **几何形变 (`Morph`)**：仅在用户触发状态改变（按压、选中、展开）时使用 `Morph(startPolygon, endPolygon)` + `*SpatialSpec()`，禁止静态页面做无意义无限循环形变。
- **无障碍降级**：在 `motion/` 层统一拦截系统 Reduce Motion，开启时自动将 `SpatialSpec` 降级为 `defaultEffectsSpec()` 或 `snap()`。

### 4. 集中封装组件 (`core/designsystem/widget`)
- **内聚封装**：`App*` 组件内部自行消化 `InteractionSource`、`ButtonDefaults.shapes()`、弹簧动效与 `*Emphasized` 字阶切换。
- **纯净签名**：`App*` 组件只暴露业务语义参数（`title`, `selected`, `onClick`, `role`），**严禁对外暴露 `Shape`、`Color`、`TextStyle`、`AnimationSpec` 参数**。

```kotlin
// ✅ Widget 封装示范 (core/designsystem/widget/AppFilterChip.kt)
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppFilterChip(label: String, selected: Boolean, onToggle: (Boolean) -> Unit) {
    ToggleButton(
        checked = selected,
        onCheckedChange = onToggle,
        shapes = ToggleButtonDefaults.shapes(
            shape = MaterialTheme.shapes.medium,
            pressedShape = MaterialTheme.shapes.small,
            checkedShape = CircleShape
        )
    ) {
        Text(
            text = label,
            style = if (selected) MaterialTheme.typography.labelLargeEmphasized 
                    else MaterialTheme.typography.labelLarge
        )
    }
}
```

---

## 三、 业务层编码红线（`feature/*` 绝对禁令）

在 `feature/` 目录下编写业务页面时，**出现以下任意一项即视为违规**：
1. ❌ **禁止导包与调用动效**：严禁出现 `androidx.compose.animation.*`、`animate*AsState`、`Animatable`、`Morph`、`MaterialTheme.motionScheme`。
2. ❌ **禁止裸用 M3 基础组件调样式**：严禁直接调用原生 `Button`、`Card` 并传参 `shape = ...`、`colors = ...`，必须使用 `AppButton`、`AppCard` 等封装组件。
3. ❌ **禁止硬编码视觉字面量**：严禁出现 `Color(0x...)`、`14.sp`、`RoundedCornerShape(12.dp)`、`FontWeight.Bold`。布局间距仅允许使用 `AppSpacing.*`。
4. ❌ **禁止手动监听 `InteractionSource`**：所有按压缩放、形变逻辑必须下沉至 `core/designsystem/widget`。

---

## 四、 Agent 执行自检清单
1. **[Theme]** 所需颜色、Emphasized 字阶、圆角 Token 是否已在 `theme/` 定义？
2. **[Rules]** 是否使用了 M3E 新组件（如 `ButtonGroup`）并遵守了同心圆角公式？
3. **[Motion]** 位移/形变是否绑定 `*SpatialSpec()`？颜色/透明度是否绑定 `*EffectsSpec()`？
4. **[Widget]** 样式与动效是否已封装进 `widget/App*`，确保 `feature/` 页面只有纯粹的布局与组件组合？