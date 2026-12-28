package dev.iwut.fortress.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Shared 120Hz-tuned spring physics & easing tokens inspired by
 * `Kyant0/AndroidLiquidGlass` and `fornewid/material-motion-compose`.
 */
val CupertinoEasing: CubicBezierEasing = CubicBezierEasing(0.2833f, 0.99f, 0.31833f, 0.99f)
const val CUPERTINO_NAV_DURATION_MS: Int = 380

val SpatialNavSpring = spring<Float>(
    dampingRatio = 0.88f,
    stiffness = 430f,
    visibilityThreshold = 0.001f,
)
val SnappySpring = spring<Float>(
    dampingRatio = 0.78f,
    stiffness = 500f,
)
val LiquidSpring = spring<Float>(
    dampingRatio = 0.64f,
    stiffness = 360f,
)

val FLOATING_NAV_BAR_CLEARANCE = 96.dp

internal data class LiquidDeformation(val scaleX: Float, val scaleY: Float)

/**
 * Computes volume-preserving squash-and-stretch scale factors for the liquid nav pill
 * from normalized horizontal travel velocity (`units = tabWidths / sec / 6`).
 */
internal fun computeLiquidPillDeformation(normalizedVelocity: Float): LiquidDeformation {
    val speed = abs(normalizedVelocity).coerceIn(0f, 1.5f)
    val stretchX = (1f + speed * 0.22f).coerceIn(1f, 1.24f)
    val squashY = (1f - speed * 0.11f).coerceIn(0.86f, 1f)
    return LiquidDeformation(scaleX = stretchX, scaleY = squashY)
}

enum class FortressTab(
    val label: String,
    val unselectedIcon: ImageVector,
    val selectedIcon: ImageVector,
    val accent: Color,
) {
    HOME(
        label = "首页",
        unselectedIcon = Icons.Outlined.Home,
        selectedIcon = Icons.Rounded.Home,
        accent = Color(0xFF007AFF),
    ),
    SCHEDULE(
        label = "课表",
        unselectedIcon = Icons.Outlined.CalendarMonth,
        selectedIcon = Icons.Rounded.CalendarMonth,
        accent = Color(0xFF34C759),
    ),
    FUNCTIONS(
        label = "功能",
        unselectedIcon = Icons.Outlined.GridView,
        selectedIcon = Icons.Rounded.GridView,
        accent = Color(0xFFAF52DE),
    ),
    PROFILE(
        label = "我的",
        unselectedIcon = Icons.Outlined.Person,
        selectedIcon = Icons.Rounded.Person,
        accent = Color(0xFFFF9500),
    ),
}

/**
 * Elastic spring-press modifier with a subtle touch-point specular highlight
 * (`InteractiveHighlight` pattern from `Kyant0/AndroidLiquidGlass`).
 * Pointer tracking uses `PointerEventPass.Initial` without consuming events, so clicks always fire.
 */
fun Modifier.bounceClickable(
    enabled: Boolean = true,
    scaleDown: Float = 0.95f,
    pressAlpha: Float = 0.90f,
    haptic: Boolean = true,
    specularGlow: Boolean = true,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) scaleDown else 1f,
        animationSpec = spring(
            dampingRatio = 0.66f,
            stiffness = 480f,
        ),
        label = "bounceScale",
    )
    val alpha by animateFloatAsState(
        targetValue = if (isPressed && enabled) pressAlpha else 1f,
        animationSpec = tween(durationMillis = 100),
        label = "bounceAlpha",
    )
    val glowAlpha by animateFloatAsState(
        targetValue = if (isPressed && enabled && specularGlow) 0.14f else 0f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 520f),
        label = "specularGlowAlpha",
    )
    var touchPosition by remember { mutableStateOf(Offset.Unspecified) }
    val hapticFeedback = LocalHapticFeedback.current

    this
        .pointerInput(enabled, specularGlow) {
            if (!enabled || !specularGlow) return@pointerInput
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                    val change = event.changes.firstOrNull() ?: continue
                    if (change.pressed) {
                        touchPosition = change.position
                    }
                }
            }
        }
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            this.alpha = alpha
            compositingStrategy = if (specularGlow && glowAlpha > 0.004f) {
                CompositingStrategy.Offscreen
            } else {
                CompositingStrategy.Auto
            }
        }
        .drawWithContent {
            drawContent()
            if (glowAlpha > 0.004f && specularGlow) {
                val center = if (touchPosition != Offset.Unspecified) {
                    touchPosition
                } else {
                    Offset(size.width * 0.5f, size.height * 0.5f)
                }
                val radius = (size.maxDimension * 0.85f).coerceAtLeast(32f)
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = glowAlpha),
                            Color.Transparent,
                        ),
                        center = center,
                        radius = radius,
                    ),
                    blendMode = BlendMode.SrcAtop,
                )
            }
        }
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = {
                if (haptic) {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                onClick()
            },
        )
}

/**
 * GPU-only one-shot staggered entrance reveal (zero per-frame relayout, 120Hz safe).
 * Waits one frame via `withFrameNanos` before launching so initial composition never eats
 * the opening spring velocity.
 */
fun Modifier.staggeredEntrance(
    index: Int,
    key: Any = Unit,
    skip: Boolean = false,
): Modifier = composed {
    if (skip) return@composed this
    val progress = remember(key) { Animatable(0f) }
    val density = LocalDensity.current
    val offsetPx = with(density) { 14.dp.toPx() }
    LaunchedEffect(key) {
        withFrameNanos { }
        val delayMs = (index.coerceIn(0, 6) * 26).toLong()
        if (delayMs > 0L) delay(delayMs)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = 0.84f,
                stiffness = 430f,
            ),
        )
    }
    this.graphicsLayer {
        val p = progress.value
        val s = 0.97f + 0.03f * p
        alpha = p.coerceIn(0f, 1f)
        translationY = (1f - p) * offsetPx
        scaleX = s
        scaleY = s
    }
}

/**
 * Smooth rolling counter text (`skydoves/compose-animations` #5 pattern).
 * Slides vertically upward when [increasing] is true, downward when false.
 */
@Composable
fun RollingCounterText(
    text: String,
    modifier: Modifier = Modifier,
    increasing: Boolean = true,
    color: Color = LocalContentColor.current,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    style: TextStyle = TextStyle.Default,
) {
    AnimatedContent(
        targetState = text,
        transitionSpec = {
            val enter = slideInVertically(
                animationSpec = spring(dampingRatio = 0.80f, stiffness = 460f),
            ) { height -> if (increasing) height / 2 else -height / 2 } + fadeIn(tween(150))
            val exit = slideOutVertically(
                animationSpec = tween(durationMillis = 120),
            ) { height -> if (increasing) -height / 2 else height / 2 } + fadeOut(tween(110))
            (enter togetherWith exit).using(SizeTransform(clip = true))
        },
        label = "rollingCounter",
        modifier = modifier,
    ) { target ->
        Text(
            text = target,
            color = color,
            fontSize = fontSize,
            fontWeight = fontWeight,
            style = style,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
fun AnimatedSyncIcon(
    isSyncing: Boolean,
    contentDescription: String,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    val angle = remember { Animatable(0f) }
    val breathScale = remember { Animatable(1f) }
    LaunchedEffect(isSyncing) {
        if (isSyncing) {
            val start = angle.value % 360f
            angle.snapTo(start)
            launch {
                breathScale.animateTo(
                    targetValue = 1.08f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 650),
                        repeatMode = RepeatMode.Reverse,
                    ),
                )
            }
            angle.animateTo(
                targetValue = start + 360f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 820, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
            )
        } else {
            launch {
                breathScale.animateTo(
                    targetValue = 1f,
                    animationSpec = SnappySpring,
                )
            }
            val rem = angle.value % 360f
            if (rem != 0f) {
                val target = ceil((angle.value / 360f).toDouble()).toFloat() * 360f
                angle.animateTo(
                    targetValue = target,
                    animationSpec = spring(dampingRatio = 0.85f, stiffness = 300f),
                )
            }
            angle.snapTo(0f)
        }
    }

    Icon(
        imageVector = Icons.Rounded.Sync,
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.graphicsLayer {
            rotationZ = angle.value
            scaleX = breathScale.value
            scaleY = breathScale.value
        },
    )
}

@Composable
fun AppleExpandableChevron(
    expanded: Boolean,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = 420f,
        ),
        label = "chevronRotation",
    )
    Icon(
        imageVector = Icons.Rounded.KeyboardArrowDown,
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.graphicsLayer { rotationZ = rotation },
    )
}

/**
 * Interactive Liquid-Glass Floating Capsule Bottom Navigation Bar
 * inspired by `Kyant0/AndroidLiquidGlass` (`LiquidBottomTabs` + `DampedDragAnimation`).
 * Supports both tap jumps and direct horizontal drag scrubbing with velocity-coupled
 * squash-and-stretch lens deformation and rubber-band capsule parallax.
 */
@Composable
fun FloatingNavBar(
    selectedTab: FortressTab,
    onSelectTab: (FortressTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val tabs = FortressTab.entries
    val selectedIndex = selectedTab.ordinal
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    val pillPos = remember { Animatable(selectedIndex.toFloat()) }
    val dragProgress = remember { Animatable(0f) }
    val barShiftPx = remember { Animatable(0f) }
    val maxBarShiftPx = with(density) { 3.5.dp.toPx() }
    val latestOnSelectTab by rememberUpdatedState(onSelectTab)
    val latestSelectedIndex by rememberUpdatedState(selectedIndex)
    var isDragging by remember { mutableStateOf(false) }
    var lastHapticTab by remember { mutableIntStateOf(selectedIndex) }

    LaunchedEffect(selectedIndex, isDragging) {
        if (!isDragging) {
            lastHapticTab = selectedIndex
            pillPos.animateTo(
                targetValue = selectedIndex.toFloat(),
                animationSpec = LiquidSpring,
            )
        }
    }

    val barBg = if (isDark) {
        Color(0xFF1C1E22).copy(alpha = 0.88f)
    } else {
        Color.White.copy(alpha = 0.88f)
    }
    val borderBrush = if (isDark) {
        Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = 0.28f),
                Color.White.copy(alpha = 0.08f),
            ),
        )
    } else {
        Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = 0.90f),
                Color.Black.copy(alpha = 0.08f),
            ),
        )
    }
    val shadowColor = Color.Black.copy(alpha = if (isDark) 0.48f else 0.14f)

    Box(
        modifier = modifier
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .graphicsLayer {
                val shift = barShiftPx.value
                val normalized = (shift / (maxBarShiftPx * 6f)).coerceIn(-1f, 1f)
                translationX = maxBarShiftPx * normalized.sign * abs(normalized) * (2f - abs(normalized))
                val pressGrow = 1f + 0.014f * dragProgress.value
                scaleX = pressGrow
                scaleY = pressGrow
            }
            .height(62.dp)
            .fillMaxWidth()
            .shadow(
                elevation = 18.dp,
                shape = CircleShape,
                ambientColor = shadowColor,
                spotColor = shadowColor,
            )
            .clip(CircleShape)
            .background(barBg)
            .border(width = 0.9.dp, brush = borderBrush, shape = CircleShape)
            .padding(horizontal = 6.dp, vertical = 5.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(tabs.size) {
                    val maxIndex = (tabs.size - 1).toFloat()
                    var dragStartX = 0f
                    var currentDragX = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { start ->
                            isDragging = true
                            dragStartX = start.x
                            currentDragX = start.x
                            lastHapticTab = pillPos.value.roundToInt().coerceIn(0, tabs.lastIndex)
                            scope.launch {
                                dragProgress.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 540f))
                            }
                        },
                        onDragEnd = {
                            val nearest = pillPos.value.roundToInt().coerceIn(0, tabs.lastIndex)
                            val changed = nearest != latestSelectedIndex
                            isDragging = false
                            scope.launch {
                                dragProgress.animateTo(0f, spring(dampingRatio = 0.75f, stiffness = 460f))
                            }
                            scope.launch {
                                barShiftPx.animateTo(0f, spring(dampingRatio = 0.70f, stiffness = 360f))
                            }
                            if (changed) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                latestOnSelectTab(tabs[nearest])
                            } else {
                                scope.launch {
                                    pillPos.animateTo(nearest.toFloat(), LiquidSpring)
                                }
                            }
                        },
                        onDragCancel = {
                            val nearest = pillPos.value.roundToInt().coerceIn(0, tabs.lastIndex)
                            isDragging = false
                            scope.launch {
                                dragProgress.animateTo(0f, spring(dampingRatio = 0.75f, stiffness = 460f))
                            }
                            scope.launch {
                                barShiftPx.animateTo(0f, spring(dampingRatio = 0.70f, stiffness = 360f))
                            }
                            scope.launch {
                                pillPos.animateTo(nearest.toFloat(), LiquidSpring)
                            }
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            currentDragX += dragAmount
                            val cellWidth = (size.width / tabs.size.toFloat()).coerceAtLeast(1f)
                            val targetPos = (pillPos.value + dragAmount / cellWidth).coerceIn(0f, maxIndex)
                            val overDrag = currentDragX - dragStartX
                            val crossed = targetPos.roundToInt().coerceIn(0, tabs.lastIndex)
                            if (crossed != lastHapticTab) {
                                lastHapticTab = crossed
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            scope.launch {
                                pillPos.snapTo(targetPos)
                                barShiftPx.snapTo(overDrag)
                            }
                        },
                    )
                },
        ) {
            val tabWidth = maxWidth / tabs.size
            val tabWidthPx = with(density) { tabWidth.toPx() }
            val activeAccentTab by remember {
                derivedStateOf { tabs[pillPos.value.roundToInt().coerceIn(0, tabs.lastIndex)] }
            }
            val pillBaseColor by animateColorAsState(
                targetValue = activeAccentTab.accent.copy(alpha = if (isDark) 0.25f else 0.14f),
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "navPillColor",
            )
            val pillSheenBrush = remember(isDark) {
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = if (isDark) 0.16f else 0.45f),
                        Color.Transparent,
                    ),
                )
            }

            Box(
                modifier = Modifier
                    .width(tabWidth)
                    .fillMaxHeight()
                    .graphicsLayer {
                        val deform = computeLiquidPillDeformation(pillPos.velocity / 6f)
                        val dragLift = 1f + 0.06f * dragProgress.value
                        translationX = pillPos.value * tabWidthPx
                        scaleX = deform.scaleX * dragLift
                        scaleY = deform.scaleY * dragLift
                    }
                    .clip(CircleShape)
                    .background(pillBaseColor)
                    .background(pillSheenBrush)
                    .border(
                        width = 0.6.dp,
                        color = Color.White.copy(alpha = if (isDark) 0.22f else 0.55f),
                        shape = CircleShape,
                    ),
            )

            Row(modifier = Modifier.fillMaxSize()) {
                tabs.forEach { tab ->
                    val isVisuallySelected = tab == activeAccentTab
                    FloatingNavTabItem(
                        tab = tab,
                        selected = isVisuallySelected,
                        dragProgressProvider = { dragProgress.value },
                        onClick = { onSelectTab(tab) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
            }
        }
    }
}

@Composable
private fun FloatingNavTabItem(
    tab: FortressTab,
    selected: Boolean,
    dragProgressProvider: () -> Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current

    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.86f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "tabPressScale",
    )
    val iconScale by animateFloatAsState(
        targetValue = if (selected) 1.09f else 1f,
        animationSpec = spring(
            dampingRatio = 0.56f,
            stiffness = 420f,
        ),
        label = "tabIconScale",
    )
    val iconLiftDp by animateDpAsState(
        targetValue = if (selected) (-1.5).dp else 0.dp,
        animationSpec = spring(
            dampingRatio = 0.62f,
            stiffness = 420f,
        ),
        label = "tabIconLift",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) tab.accent else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(durationMillis = 160),
        label = "tabColor",
    )

    Column(
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Crossfade(
            targetState = selected,
            animationSpec = tween(durationMillis = 150),
            label = "tabIconCrossfade",
        ) { isSelected ->
            Icon(
                imageVector = if (isSelected) tab.selectedIcon else tab.unselectedIcon,
                contentDescription = tab.label,
                tint = contentColor,
                modifier = Modifier
                    .size(22.dp)
                    .graphicsLayer {
                        val dragBoost = if (isSelected) 0.06f * dragProgressProvider() else 0f
                        val s = iconScale + dragBoost
                        scaleX = s
                        scaleY = s
                        translationY = iconLiftDp.toPx()
                    },
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = tab.label,
            color = contentColor,
            fontSize = 10.5.sp,
            lineHeight = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
fun MenuGroup(
    modifier: Modifier = Modifier,
    title: String? = null,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 16.dp, bottom = 7.dp),
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = SquircleShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                width = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
            ),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                content = content,
            )
        }
        if (!footer.isNullOrBlank()) {
            Text(
                text = footer,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 7.dp),
            )
        }
    }
}

@Composable
fun MenuDivider(startPadding: androidx.compose.ui.unit.Dp = 60.dp) {
    HorizontalDivider(
        modifier = Modifier.padding(start = startPadding),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
    )
}

@Composable
fun MenuItem(
    icon: ImageVector,
    iconBg: Color,
    label: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    value: String? = null,
    labelColor: Color = Color.Unspecified,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val rowModifier = if (onClick != null) {
        modifier
            .fillMaxWidth()
            .bounceClickable(enabled = enabled, scaleDown = 0.985f, onClick = onClick)
    } else {
        modifier.fillMaxWidth()
    }
    val resolvedLabelColor = if (labelColor == Color.Unspecified) {
        MaterialTheme.colorScheme.onSurface
    } else {
        labelColor
    }

    Row(
        modifier = rowModifier.padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(SquircleShape(7.dp))
                .background(iconBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(17.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Medium,
                color = if (enabled) resolvedLabelColor else resolvedLabelColor.copy(alpha = 0.45f),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!value.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = value,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (trailing != null) {
            Spacer(modifier = Modifier.width(12.dp))
            trailing()
        } else if (onClick != null) {
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

/**
 * Native iOS-style switch inspired by `alexzhirkevich/compose-cupertino` and
 * `Kyant0/AndroidLiquidGlass`. Features a 51×31 pill track, stretching thumb on press,
 * inner specular rim, crisp spring slide, and subtle haptics.
 */
@Composable
fun AppleSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current

    val trackColor by animateColorAsState(
        targetValue = when {
            checked -> if (isDark) Color(0xFF30D158) else Color(0xFF34C759)
            else -> if (isDark) Color(0xFF39393D) else Color(0xFFE5E5EA)
        },
        animationSpec = tween(durationMillis = 180),
        label = "appleSwitchTrack",
    )
    val thumbWidth by animateDpAsState(
        targetValue = if (isPressed && enabled) 32.dp else 27.dp,
        animationSpec = spring(dampingRatio = 0.74f, stiffness = 540f),
        label = "appleSwitchThumbW",
    )
    val travelDistance = 51.dp - 4.dp - thumbWidth
    val thumbOffsetX by animateDpAsState(
        targetValue = if (checked) travelDistance else 0.dp,
        animationSpec = spring(dampingRatio = 0.74f, stiffness = 540f),
        label = "appleSwitchThumbX",
    )

    Box(
        modifier = modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .width(51.dp)
            .height(31.dp)
            .clip(CircleShape)
            .background(trackColor)
            .border(
                width = 0.6.dp,
                color = Color.White.copy(alpha = if (checked) 0.25f else 0.08f),
                shape = CircleShape,
            )
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = interactionSource,
                indication = null,
                onValueChange = { next ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCheckedChange(next)
                },
            )
            .padding(2.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset { IntOffset(x = thumbOffsetX.roundToPx(), y = 0) }
                .width(thumbWidth)
                .height(27.dp)
                .shadow(
                    elevation = 2.5.dp,
                    shape = CircleShape,
                    ambientColor = Color.Black.copy(alpha = 0.22f),
                    spotColor = Color.Black.copy(alpha = 0.22f),
                )
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.White, Color(0xFFF6F7F9)),
                    ),
                )
                .border(
                    width = 0.5.dp,
                    color = Color.Black.copy(alpha = 0.04f),
                    shape = CircleShape,
                ),
        )
    }
}
