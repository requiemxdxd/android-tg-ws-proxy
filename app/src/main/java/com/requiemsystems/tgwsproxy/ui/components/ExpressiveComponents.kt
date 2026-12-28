package com.requiemsystems.tgwsproxy.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.requiemsystems.tgwsproxy.ui.theme.SemanticColors

/**
 * Material 3 Expressive motion tokens:
 * - Spatial springs drive shape morphs, scales, and movement (tactile, lively settle)
 * - Effects springs drive color/alpha transitions (critically damped, zero overshoot)
 */
val ExpressiveEase = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
val ExpressiveSpatialSpring = spring<Float>(
    dampingRatio = 0.76f,
    stiffness = 520f
)
val ExpressiveShapeSpring = spring<Dp>(
    dampingRatio = 0.84f,
    stiffness = 680f
)
val ExpressiveEffectsSpring = spring<Color>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = 800f
)

// Cached shapes to avoid per-recomposition allocations
private val CardOuterShape = RoundedCornerShape(24.dp)
private val ControlOuterShape = RoundedCornerShape(24.dp)
private val ControlInnerShape = RoundedCornerShape(14.dp)
private val NavBarOuterShape = CircleShape
private val NavBarInnerShape = CircleShape
private val TagShape = CircleShape

@Composable
fun isThemeDark(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

@Composable
fun hairlineColor(): Color {
    val alpha = if (isThemeDark()) 0.26f else 0.40f
    return MaterialTheme.colorScheme.outlineVariant.copy(alpha = alpha)
}

@Composable
fun semanticPositive(): Color = if (isThemeDark()) SemanticColors.positiveDark else SemanticColors.positiveLight

@Composable
fun semanticWarning(): Color = if (isThemeDark()) SemanticColors.warningDark else SemanticColors.warningLight

@Composable
fun semanticNegative(): Color = if (isThemeDark()) SemanticColors.negativeDark else SemanticColors.negativeLight

/**
 * Material 3 Expressive surface container card using pure tonal elevation (no wireframe borders
 * unless explicitly requested via [borderColor]).
 */
@Composable
fun ExpressiveCard(
    modifier: Modifier = Modifier,
    accented: Boolean = false,
    containerColor: Color = Color.Unspecified,
    contentColor: Color = Color.Unspecified,
    borderColor: Color = Color.Unspecified,
    shape: RoundedCornerShape = CardOuterShape,
    contentPadding: PaddingValues = PaddingValues(20.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(12.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val resolvedContainer = when {
        containerColor != Color.Unspecified -> containerColor
        accented -> lerp(cs.surfaceContainerHigh, cs.primaryContainer, 0.34f)
        else -> cs.surfaceContainer
    }
    val resolvedContent = if (contentColor != Color.Unspecified) contentColor else cs.onSurface
    val resolvedBorder = if (borderColor != Color.Unspecified) BorderStroke(1.dp, borderColor) else null

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = resolvedContainer,
        contentColor = resolvedContent,
        border = resolvedBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            verticalArrangement = verticalArrangement,
            content = content
        )
    }
}

/**
 * Clean Material 3 section header: tinted 20dp icon + bold title (avoids nested box clutter).
 */
@Composable
fun ExpressiveSectionHeader(
    title: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        trailing?.invoke()
    }
}

/**
 * Accessible M3 toggle row (48dp+ touch target, single Switch semantic node for TalkBack).
 */
@Composable
fun ExpressiveToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(ControlInnerShape)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { next ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCheckedChange(next)
                }
            )
            .padding(horizontal = 0.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                }
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (enabled) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    }
                )
            }
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = null,
            thumbContent = if (checked) {
                {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(SwitchDefaults.IconSize)
                    )
                }
            } else {
                null
            }
        )
    }
}

/**
 * Borderless tonal M3 segmented control (48dp touch height, RadioButton semantics).
 */
@Composable
fun <T> ExpressiveSegmentedRow(
    items: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 48.dp,
    enabled: Boolean = true
) {
    val haptic = LocalHapticFeedback.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = height)
            .height(height),
        shape = ControlOuterShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (enabled) 1f else 0.5f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items.forEachIndexed { index, (value, label) ->
                val isSelected = value == selected
                val isFirst = index == 0
                val isLast = index == items.lastIndex
                val bg by animateColorAsState(
                    targetValue = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (enabled) 1f else 0.45f)
                    } else {
                        Color.Transparent
                    },
                    animationSpec = ExpressiveEffectsSpring,
                    label = "seg_bg"
                )
                val fg by animateColorAsState(
                    targetValue = if (isSelected) {
                        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = if (enabled) 1f else 0.45f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.45f)
                    },
                    animationSpec = ExpressiveEffectsSpring,
                    label = "seg_fg"
                )
                // Keep outer capsule corners strictly concentric (24dp - 4dp padding = 20dp)
                // so selected items never poke outside the rounded container track.
                val innerRadius = ((height - 8.dp) / 2f).coerceAtLeast(12.dp)
                val seamCorner by animateDpAsState(
                    targetValue = if (isSelected) 10.dp else innerRadius,
                    animationSpec = ExpressiveShapeSpring,
                    label = "seg_seam_corner"
                )
                val segShape = remember(isFirst, isLast, innerRadius, seamCorner) {
                    RoundedCornerShape(
                        topStart = if (isFirst) innerRadius else seamCorner,
                        bottomStart = if (isFirst) innerRadius else seamCorner,
                        topEnd = if (isLast) innerRadius else seamCorner,
                        bottomEnd = if (isLast) innerRadius else seamCorner
                    )
                }
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(segShape)
                        .selectable(
                            selected = isSelected,
                            enabled = enabled,
                            role = Role.RadioButton,
                            onClick = {
                                if (!isSelected) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelect(value)
                                }
                            }
                        ),
                    shape = segShape,
                    color = bg,
                    contentColor = fg
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/**
 * Tactile Material 3 Expressive Power Toggle:
 * - Inactive / stopped = full circle (40dp radius on 80dp tile)
 * - Connecting = mid-morph squircle (28dp) with subtle breathing scale
 * - Active / running = rounded square (22dp radius on 80dp tile)
 * - Pressed = tighter squircle (16dp) + spring scale (GPU-only graphicsLayer)
 * - Full Switch accessibility semantics with explicit action & state descriptions
 */
@Composable
fun ExpressivePowerTile(
    isRunning: Boolean,
    isConnecting: Boolean,
    onClick: () -> Unit,
    contentDescriptionText: String,
    stateDescriptionText: String,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val cs = MaterialTheme.colorScheme

    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.91f else 1f,
        animationSpec = ExpressiveSpatialSpring,
        label = "power_press"
    )
    val pulseScale = if (isConnecting && !isRunning) {
        val transition = rememberInfiniteTransition(label = "power_connecting")
        val value by transition.animateFloat(
            initialValue = 0.96f,
            targetValue = 1.03f,
            animationSpec = infiniteRepeatable(
                animation = tween(720, easing = ExpressiveEase),
                repeatMode = RepeatMode.Reverse
            ),
            label = "power_pulse"
        )
        value
    } else {
        1f
    }
    val corner by animateDpAsState(
        targetValue = when {
            pressed -> 16.dp
            isRunning -> 22.dp
            isConnecting -> 28.dp
            else -> 40.dp
        },
        animationSpec = ExpressiveShapeSpring,
        label = "power_morph"
    )
    val containerColor by animateColorAsState(
        targetValue = when {
            isRunning -> cs.primary
            isConnecting -> cs.secondaryContainer
            else -> cs.surfaceContainerHighest
        },
        animationSpec = ExpressiveEffectsSpring,
        label = "power_bg"
    )
    val contentColor by animateColorAsState(
        targetValue = when {
            isRunning -> cs.onPrimary
            isConnecting -> cs.onSecondaryContainer
            else -> cs.onSurface
        },
        animationSpec = ExpressiveEffectsSpring,
        label = "power_fg"
    )

    Surface(
        modifier = modifier
            .size(80.dp)
            .graphicsLayer {
                val s = pressScale * pulseScale
                scaleX = s
                scaleY = s
            }
            .semantics {
                role = Role.Switch
                contentDescription = contentDescriptionText
                stateDescription = stateDescriptionText
            },
        shape = RoundedCornerShape(corner),
        color = containerColor,
        contentColor = contentColor,
        interactionSource = interactionSource,
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        }
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Icon(
                imageVector = Icons.Rounded.PowerSettingsNew,
                contentDescription = null,
                modifier = Modifier.size(32.dp)
            )
        }
    }
}

/**
 * M3 Expressive icon button tile: circular when resting, morphs to a rounded square when
 * active or pressed via spatial spring.
 */
@Composable
fun ExpressiveIconTileButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    active: Boolean = false,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor: Color = MaterialTheme.colorScheme.primary,
    size: Dp = 52.dp,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val corner by animateDpAsState(
        targetValue = if (active || pressed) 14.dp else size / 2f,
        animationSpec = ExpressiveShapeSpring,
        label = "icon_tile_corner"
    )
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = ExpressiveSpatialSpring,
        label = "icon_tile_scale"
    )

    Surface(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        interactionSource = interactionSource,
        shape = RoundedCornerShape(corner),
        color = containerColor,
        contentColor = contentColor,
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/**
 * Product signature detail: live status dot + monospace hop strip (`● 127.0.0.1:1443 → CF WS`).
 */
@Composable
fun TunnelHopSignature(
    endpoint: String,
    activeRoute: String?,
    isRunning: Boolean,
    isConnecting: Boolean,
    modifier: Modifier = Modifier
) {
    val targetDotColor = when {
        isRunning -> semanticPositive()
        isConnecting -> semanticWarning()
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    }
    val dotColor by animateColorAsState(
        targetValue = targetDotColor,
        animationSpec = ExpressiveEffectsSpring,
        label = "hop_dot_color"
    )
    val hopText = when {
        isRunning && !activeRoute.isNullOrBlank() -> "$endpoint → $activeRoute"
        isRunning -> "$endpoint → Auto"
        else -> endpoint
    }

    val dotAlpha = if (isConnecting && !isRunning) {
        val transition = rememberInfiniteTransition(label = "hop_dot_pulse")
        val value by transition.animateFloat(
            initialValue = 0.4f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(640, easing = ExpressiveEase),
                repeatMode = RepeatMode.Reverse
            ),
            label = "hop_dot_alpha"
        )
        value
    } else {
        1f
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .graphicsLayer { alpha = dotAlpha }
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = hopText,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontFeatureSettings = "tnum"
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Monospace tag with optional Material You accent container.
 */
@Composable
fun MonoTag(
    text: String,
    dotColor: Color? = null,
    accented: Boolean = false,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val bg = if (accented) cs.surfaceContainerHigh else cs.surfaceContainerHigh
    val fg = if (accented) cs.primary else cs.onSurfaceVariant

    Surface(
        modifier = modifier.defaultMinSize(minHeight = 28.dp),
        shape = TagShape,
        color = bg,
        contentColor = fg
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (dotColor != null) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum"
                ),
                fontWeight = if (accented) FontWeight.SemiBold else FontWeight.Medium,
                color = fg,
                maxLines = 1
            )
        }
    }
}

/**
 * Borderless tonal route badge pill for LiveTelemetryCard and LogsScreen using Material You roles.
 */
@Composable
fun RouteBadgePill(
    text: String,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val (bg, fg, dot) = when {
        text.contains("H2", ignoreCase = true) -> Triple(
            cs.tertiaryContainer,
            cs.onTertiaryContainer,
            cs.tertiary
        )
        text.contains("CF", ignoreCase = true) || text.contains("Worker", ignoreCase = true) -> Triple(
            cs.primaryContainer,
            cs.onPrimaryContainer,
            cs.primary
        )
        text.contains("WS", ignoreCase = true) -> Triple(
            cs.secondaryContainer,
            cs.onSecondaryContainer,
            semanticPositive()
        )
        else -> Triple(
            cs.surfaceContainerHighest,
            cs.onSurfaceVariant,
            cs.outline
        )
    }

    Surface(
        modifier = modifier.defaultMinSize(minHeight = 28.dp),
        shape = CircleShape,
        color = bg,
        contentColor = fg
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dot)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum"
                ),
                fontWeight = FontWeight.SemiBold,
                color = fg,
                maxLines = 1
            )
        }
    }
}

@Immutable
data class ExpressiveNavDestination(
    val label: String,
    val icon: ImageVector
)

/**
 * Material 3 Expressive borderless floating pill bottom navigation bar:
 * - When [pagerPosition] is provided, the active indicator tracks the user's finger 1:1
 *   inside `graphicsLayer` with zero recompositions during swipe.
 * - Tonal surface with crisp spring icon feedback & Tab accessibility semantics.
 */
@Composable
fun ExpressiveFloatingNavBar(
    destinations: List<ExpressiveNavDestination>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    pagerPosition: (() -> Float)? = null
) {
    val haptic = LocalHapticFeedback.current
    val cs = MaterialTheme.colorScheme
    val fallbackIndex by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = ExpressiveSpatialSpring,
        label = "nav_pill_offset"
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp),
            shape = NavBarOuterShape,
            color = cs.surfaceContainerHigh,
            contentColor = cs.onSurface,
            border = BorderStroke(0.5.dp, cs.outlineVariant.copy(alpha = 0.28f)),
            tonalElevation = 0.dp,
            shadowElevation = 4.dp
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(4.dp)
            ) {
                val slotWidth = maxWidth / destinations.size
                val slotWidthPx = with(LocalDensity.current) { slotWidth.toPx() }
                val maxIndex = (destinations.size - 1).coerceAtLeast(0).toFloat()

                Surface(
                    modifier = Modifier
                        .graphicsLayer {
                            val rawPos = pagerPosition?.invoke() ?: fallbackIndex
                            translationX = slotWidthPx * rawPos.coerceIn(0f, maxIndex)
                        }
                        .width(slotWidth)
                        .fillMaxHeight(),
                    shape = NavBarInnerShape,
                    color = cs.primaryContainer
                ) {}

                Row(modifier = Modifier.fillMaxSize()) {
                    destinations.forEachIndexed { idx, dest ->
                        val selected = idx == selectedIndex
                        val tint by animateColorAsState(
                            targetValue = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                            animationSpec = ExpressiveEffectsSpring,
                            label = "nav_tint_$idx"
                        )
                        val iconScale by animateFloatAsState(
                            targetValue = if (selected) 1.1f else 1f,
                            animationSpec = ExpressiveSpatialSpring,
                            label = "nav_icon_scale_$idx"
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(NavBarInnerShape)
                                .selectable(
                                    selected = selected,
                                    role = Role.Tab,
                                    onClick = {
                                        if (!selected) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onSelect(idx)
                                        }
                                    }
                                ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = dest.icon,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier
                                    .size(20.dp)
                                    .graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    }
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = dest.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = tint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
    }
}
