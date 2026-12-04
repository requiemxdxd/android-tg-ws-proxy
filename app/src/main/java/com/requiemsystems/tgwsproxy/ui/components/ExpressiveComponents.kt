package com.requiemsystems.tgwsproxy.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.requiemsystems.tgwsproxy.ui.theme.SemanticColors

/**
 * Single crisp easing curve across the whole app (no bouncy overshoot).
 */
val ExpressiveEase = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

// Cached shapes to avoid per-recomposition allocations
private val CardOuterShape = RoundedCornerShape(24.dp)
private val ControlOuterShape = RoundedCornerShape(16.dp)
private val ControlInnerShape = RoundedCornerShape(12.dp)
private val HeaderBadgeShape = RoundedCornerShape(12.dp)
private val NavBarOuterShape = RoundedCornerShape(28.dp)
private val NavBarInnerShape = RoundedCornerShape(24.dp)
private val TagShape = RoundedCornerShape(10.dp)

@Composable
fun isThemeDark(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

@Composable
fun hairlineColor(): Color {
    val alpha = if (isThemeDark()) 0.65f else 0.85f
    return MaterialTheme.colorScheme.outlineVariant.copy(alpha = alpha)
}

@Composable
fun semanticPositive(): Color = if (isThemeDark()) SemanticColors.positiveDark else SemanticColors.positiveLight

@Composable
fun semanticWarning(): Color = if (isThemeDark()) SemanticColors.warningDark else SemanticColors.warningLight

@Composable
fun semanticNegative(): Color = if (isThemeDark()) SemanticColors.negativeDark else SemanticColors.negativeLight

/**
 * Material 3 Expressive surface container card with optional Material You accent tinting.
 * - Uses system Material You tonal surfaces (`surfaceContainer` / `primaryContainer` blend)
 * - Crisp tonal border derived from `outlineVariant` / `primary`
 */
@Composable
fun ExpressiveCard(
    modifier: Modifier = Modifier,
    accented: Boolean = false,
    containerColor: Color = Color.Unspecified,
    contentColor: Color = Color.Unspecified,
    borderColor: Color = Color.Unspecified,
    contentPadding: PaddingValues = PaddingValues(20.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(12.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val resolvedContainer = when {
        containerColor != Color.Unspecified -> containerColor
        accented -> lerp(cs.surfaceContainerHigh, cs.primaryContainer, 0.24f)
        else -> cs.surfaceContainer
    }
    val resolvedContent = if (contentColor != Color.Unspecified) contentColor else cs.onSurface
    val resolvedBorder = when {
        borderColor != Color.Unspecified -> borderColor
        accented -> cs.primary.copy(alpha = if (isThemeDark()) 0.30f else 0.38f)
        else -> cs.outlineVariant.copy(alpha = if (isThemeDark()) 0.65f else 0.85f)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CardOuterShape,
        color = resolvedContainer,
        contentColor = resolvedContent,
        border = BorderStroke(1.dp, resolvedBorder),
        tonalElevation = if (accented) 3.dp else 1.dp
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
 * Material You accented section header: 34dp `primaryContainer` squircle icon badge + bold title.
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
        Surface(
            shape = HeaderBadgeShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
        ) {
            Box(
                modifier = Modifier.size(34.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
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
 * Uniform touch row (48dp min height) on 4dp grid without corner-clipping text.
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
            .clickable(enabled = enabled) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            }
            .padding(horizontal = 4.dp, vertical = 6.dp),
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
            onCheckedChange = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(it)
            },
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
 * Nested-radius Material 3 Expressive segmented control:
 * Outer 16dp container with 4dp padding -> exact 12dp inner Material You `primaryContainer` pill.
 */
@Composable
fun <T> ExpressiveSegmentedRow(
    items: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 44.dp,
    enabled: Boolean = true
) {
    val haptic = LocalHapticFeedback.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(height),
        shape = ControlOuterShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (enabled) 1f else 0.5f),
        border = BorderStroke(1.dp, hairlineColor())
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            for ((value, label) in items) {
                val isSelected = value == selected
                val bg by animateColorAsState(
                    targetValue = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (enabled) 1f else 0.45f)
                    } else {
                        Color.Transparent
                    },
                    animationSpec = tween(180, easing = ExpressiveEase),
                    label = "seg_bg"
                )
                val fg by animateColorAsState(
                    targetValue = if (isSelected) {
                        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = if (enabled) 1f else 0.45f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.45f)
                    },
                    animationSpec = tween(180, easing = ExpressiveEase),
                    label = "seg_fg"
                )
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    shape = ControlInnerShape,
                    color = bg,
                    contentColor = fg,
                    border = if (isSelected) {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 0.25f else 0.12f))
                    } else {
                        null
                    },
                    onClick = {
                        if (enabled && !isSelected) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(value)
                        }
                    }
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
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
 * - Morphs cleanly between a 20dp squircle (stopped) and a 36dp circle (running)
 * - Uses GPU-only graphicsLayer scale (zero layout invalidation on press)
 * - Full Material You accent presence in both idle and active states
 */
@Composable
fun ExpressivePowerTile(
    isRunning: Boolean,
    isConnecting: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val cs = MaterialTheme.colorScheme

    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = tween(140, easing = ExpressiveEase),
        label = "power_press"
    )
    val corner by animateDpAsState(
        targetValue = if (isRunning) 36.dp else 20.dp,
        animationSpec = tween(260, easing = ExpressiveEase),
        label = "power_morph"
    )
    val containerColor by animateColorAsState(
        targetValue = when {
            isRunning -> cs.primary
            isConnecting -> cs.primaryContainer
            else -> lerp(cs.surfaceContainerHighest, cs.primaryContainer, 0.35f)
        },
        animationSpec = tween(220, easing = ExpressiveEase),
        label = "power_bg"
    )
    val contentColor by animateColorAsState(
        targetValue = when {
            isRunning -> cs.onPrimary
            isConnecting -> cs.onPrimaryContainer
            else -> cs.primary
        },
        animationSpec = tween(220, easing = ExpressiveEase),
        label = "power_fg"
    )

    Surface(
        modifier = modifier
            .size(72.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        shape = RoundedCornerShape(corner),
        color = containerColor,
        contentColor = contentColor,
        border = if (!isRunning) BorderStroke(1.dp, cs.primary.copy(alpha = 0.32f)) else null,
        tonalElevation = if (isRunning) 4.dp else 2.dp,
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
                modifier = Modifier.size(30.dp)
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
    val dotColor = when {
        isRunning -> semanticPositive()
        isConnecting -> semanticWarning()
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    }
    val hopText = when {
        isRunning && !activeRoute.isNullOrBlank() -> "$endpoint → $activeRoute"
        isRunning -> "$endpoint → Auto"
        else -> endpoint
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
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
    val bg = if (accented) cs.primaryContainer else cs.surfaceContainerHigh
    val fg = if (accented) cs.onPrimaryContainer else cs.onSurfaceVariant
    val border = if (accented) cs.primary.copy(alpha = 0.25f) else hairlineColor()

    Surface(
        modifier = modifier.defaultMinSize(minHeight = 26.dp),
        shape = TagShape,
        color = bg,
        contentColor = fg,
        border = BorderStroke(1.dp, border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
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
                color = fg,
                maxLines = 1
            )
        }
    }
}

/**
 * Accented route badge pill for LiveTelemetryCard and LogsScreen using Material You palette roles.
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
        contentColor = fg,
        border = BorderStroke(1.dp, fg.copy(alpha = 0.16f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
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
 * Material 3 Expressive floating pill bottom navigation bar:
 * - Accented Material You surface with GPU-only `graphicsLayer` pill slide (zero relayout per frame)
 */
@Composable
fun ExpressiveFloatingNavBar(
    destinations: List<ExpressiveNavDestination>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val cs = MaterialTheme.colorScheme
    val animatedIndex by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = tween(220, easing = ExpressiveEase),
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
            color = lerp(cs.surfaceContainerHigh, cs.primaryContainer, 0.16f),
            contentColor = cs.onSurface,
            border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.22f)),
            tonalElevation = 4.dp
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(4.dp)
            ) {
                val slotWidth = maxWidth / destinations.size
                val slotWidthPx = with(LocalDensity.current) { slotWidth.toPx() }

                Surface(
                    modifier = Modifier
                        .graphicsLayer {
                            translationX = slotWidthPx * animatedIndex
                        }
                        .width(slotWidth)
                        .fillMaxHeight(),
                    shape = NavBarInnerShape,
                    color = cs.primaryContainer,
                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.22f))
                ) {}

                Row(modifier = Modifier.fillMaxSize()) {
                    destinations.forEachIndexed { idx, dest ->
                        val selected = idx == selectedIndex
                        val tint by animateColorAsState(
                            targetValue = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                            animationSpec = tween(180, easing = ExpressiveEase),
                            label = "nav_tint_$idx"
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(NavBarInnerShape)
                                .clickable {
                                    if (!selected) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onSelect(idx)
                                    }
                                },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = dest.icon,
                                contentDescription = dest.label,
                                tint = tint,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = dest.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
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
