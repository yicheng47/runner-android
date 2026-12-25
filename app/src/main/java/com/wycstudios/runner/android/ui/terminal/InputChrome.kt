package com.wycstudios.runner.android.ui.terminal

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.terminal.ALT
import com.wycstudios.runner.android.terminal.CTRL
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.floor

@Composable
internal fun DraftPanel(
    text: String,
    enabled: Boolean,
    showKeyboard: Boolean,
    onChange: (String) -> Unit,
    onCancel: () -> Unit,
    onSend: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val focus = remember { FocusRequester() }
    val ime = LocalSoftwareKeyboardController.current
    BoxWithConstraints(Modifier.fillMaxWidth().background(colors.panel)) {
        LaunchedEffect(showKeyboard) {
            if (showKeyboard) {
                focus.requestFocus()
                ime?.show()
            }
        }
        val compact = maxHeight < 164.dp
        val actions: @Composable RowScope.() -> Unit = {
            Text(stringResource(R.string.common_cancel), color = colors.fg2, fontSize = 14.sp, modifier = Modifier.clickable(onClick = onCancel)
                .padding(horizontal = if (compact) 12.dp else 0.dp, vertical = 10.dp))
            if (!compact) Text(stringResource(R.string.terminal_draft_hint), color = colors.fg3, fontSize = 11.sp,
                lineHeight = 13.sp, modifier = Modifier.weight(1f).padding(horizontal = 9.dp))
            Button(onClick = onSend, enabled = enabled && text.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = 18.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.accentInk)) {
                Text(stringResource(R.string.common_send))
            }
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = if (compact) 2.dp else 6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(
                    value = text, onValueChange = onChange, minLines = 2, maxLines = if (compact) 2 else 4,
                    textStyle = TextStyle(color = colors.fg, fontSize = 15.sp, lineHeight = 20.sp),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.weight(1f).focusRequester(focus)
                        .background(colors.raised, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = if (compact) 3.dp else 12.dp),
                    decorationBox = { inner ->
                        Box {
                            if (text.isEmpty()) Text(stringResource(R.string.terminal_draft_label), fontSize = 15.sp, color = colors.fg3)
                            inner()
                        }
                    },
                )
                if (compact) actions()
            }
            if (!compact) Row(Modifier.fillMaxWidth().height(48.dp),
                verticalAlignment = Alignment.CenterVertically, content = actions)
        }
    }
}

private data class KeyIconSpec(
    val icon: ImageVector,
    @param:StringRes val contentDescriptionRes: Int,
)

private val KEY_BAR_ICONS: Map<String, KeyIconSpec> = mapOf(
    "tab" to KeyIconSpec(RunnerIcons.Tab, R.string.terminal_key_tab),
    "shiftTab" to KeyIconSpec(RunnerIcons.ShiftTab, R.string.terminal_key_shift_tab),
    "return" to KeyIconSpec(RunnerIcons.Return, R.string.terminal_key_return),
    "paste" to KeyIconSpec(RunnerIcons.Clipboard, R.string.terminal_key_paste),
    "up" to KeyIconSpec(RunnerIcons.ArrowUp, R.string.terminal_key_up),
    "down" to KeyIconSpec(RunnerIcons.ArrowDown, R.string.terminal_key_down),
    "left" to KeyIconSpec(RunnerIcons.ArrowLeft, R.string.terminal_key_left),
    "right" to KeyIconSpec(RunnerIcons.ArrowRight, R.string.terminal_key_right),
)

private val AGENT_MORE_KEYS = listOf("/", "@", "shiftTab", "left", "up", "down", "right")
private val SHELL_MORE_KEYS = listOf("^R", "~", "shiftTab", "left", "up", "down", "right")
private val REPEATING_ARROW_TOKENS = setOf("left", "up", "down", "right")

internal fun terminalMoreKeys(shell: Boolean) = if (shell) SHELL_MORE_KEYS else AGENT_MORE_KEYS

internal data class KeyBarStripLayout(
    val slotWidthDp: Float,
    val moreIndicatorSizeDp: Float,
    val keyHorizontalPaddingDp: Float,
    val edgePaddingDp: Float,
    val useEqualWeights: Boolean,
    val overflowScroll: Boolean,
) {
    fun trailingHighlightGapDp(availableWidthDp: Float, itemCount: Int): Float {
        if (itemCount <= 0 || !availableWidthDp.isFinite() || availableWidthDp <= 0f) return 0f
        return when {
            useEqualWeights -> edgePaddingDp + ((slotWidthDp - moreIndicatorSizeDp) / 2f).coerceAtLeast(0f)
            overflowScroll -> edgePaddingDp + ((slotWidthDp - moreIndicatorSizeDp) / 2f).coerceAtLeast(0f)
            else -> {
                val outerGap = ((availableWidthDp - itemCount * slotWidthDp) / (itemCount + 1)).coerceAtLeast(0f)
                outerGap + ((slotWidthDp - moreIndicatorSizeDp) / 2f).coerceAtLeast(0f)
            }
        }
    }

    companion object {
        const val IDEAL_SLOT_WIDTH_DP: Float = 38f
        const val MAX_MORE_INDICATOR_SIZE_DP: Float = 36f
        const val MIN_EVEN_SLOT_WIDTH_DP: Float = 34f
        const val OVERFLOW_SLOT_WIDTH_DP: Float = 36f
        const val OVERFLOW_ITEM_SPACING_DP: Float = 4f
        const val OVERFLOW_EDGE_PADDING_DP: Float = 4f
        const val COMPACT_EXPANDED_EDGE_PADDING_DP: Float = 3f
        const val COMPACT_EXPANDED_INDICATOR_INSET_DP: Float = 3f
        const val DEFAULT_KEY_HORIZONTAL_PADDING_DP: Float = 6f
        const val COMPACT_KEY_HORIZONTAL_PADDING_DP: Float = 4f
        private const val MIN_EXPANDED_SPACE_EVENLY_GAP_DP: Float = 3f
        private const val ROUNDING_SLACK_DP: Float = 4f

        fun resolve(
            availableWidthDp: Float,
            itemCount: Int,
            scrollable: Boolean,
        ): KeyBarStripLayout {
            if (itemCount <= 0 || !availableWidthDp.isFinite() || availableWidthDp <= 0f) {
                return KeyBarStripLayout(
                    slotWidthDp = IDEAL_SLOT_WIDTH_DP,
                    moreIndicatorSizeDp = MAX_MORE_INDICATOR_SIZE_DP,
                    keyHorizontalPaddingDp = DEFAULT_KEY_HORIZONTAL_PADDING_DP,
                    edgePaddingDp = 0f,
                    useEqualWeights = false,
                    overflowScroll = false,
                )
            }
            if (!scrollable) {
                val expandedSpaceEvenlyMin =
                    itemCount * IDEAL_SLOT_WIDTH_DP + (itemCount + 1) * MIN_EXPANDED_SPACE_EVENLY_GAP_DP
                if (availableWidthDp >= expandedSpaceEvenlyMin) {
                    return KeyBarStripLayout(
                        slotWidthDp = IDEAL_SLOT_WIDTH_DP,
                        moreIndicatorSizeDp = MAX_MORE_INDICATOR_SIZE_DP,
                        keyHorizontalPaddingDp = 0f,
                        edgePaddingDp = 0f,
                        useEqualWeights = false,
                        overflowScroll = false,
                    )
                }
                val edgePadding = if (availableWidthDp > 2f * COMPACT_EXPANDED_EDGE_PADDING_DP + itemCount) {
                    COMPACT_EXPANDED_EDGE_PADDING_DP
                } else {
                    0f
                }
                val usableWidth = (availableWidthDp - 2f * edgePadding).coerceAtLeast(1f)
                val perSlot = (usableWidth / itemCount).coerceAtLeast(1f)
                val indicator = (perSlot - COMPACT_EXPANDED_INDICATOR_INSET_DP)
                    .coerceAtLeast(perSlot * 0.8f)
                    .coerceAtMost(MAX_MORE_INDICATOR_SIZE_DP)
                return KeyBarStripLayout(
                    slotWidthDp = perSlot,
                    moreIndicatorSizeDp = indicator,
                    keyHorizontalPaddingDp = 0f,
                    edgePaddingDp = edgePadding,
                    useEqualWeights = true,
                    overflowScroll = false,
                )
            }
            if (availableWidthDp >= itemCount * IDEAL_SLOT_WIDTH_DP + ROUNDING_SLACK_DP) {
                return KeyBarStripLayout(
                    slotWidthDp = IDEAL_SLOT_WIDTH_DP,
                    moreIndicatorSizeDp = MAX_MORE_INDICATOR_SIZE_DP,
                    keyHorizontalPaddingDp = DEFAULT_KEY_HORIZONTAL_PADDING_DP,
                    edgePaddingDp = 0f,
                    useEqualWeights = false,
                    overflowScroll = false,
                )
            }
            val fittedSlot = floor((availableWidthDp - ROUNDING_SLACK_DP) / itemCount)
            if (fittedSlot >= MIN_EVEN_SLOT_WIDTH_DP) {
                return KeyBarStripLayout(
                    slotWidthDp = fittedSlot,
                    moreIndicatorSizeDp = fittedSlot.coerceAtMost(MAX_MORE_INDICATOR_SIZE_DP),
                    keyHorizontalPaddingDp = COMPACT_KEY_HORIZONTAL_PADDING_DP,
                    edgePaddingDp = 0f,
                    useEqualWeights = false,
                    overflowScroll = false,
                )
            }
            return KeyBarStripLayout(
                slotWidthDp = OVERFLOW_SLOT_WIDTH_DP,
                moreIndicatorSizeDp = MAX_MORE_INDICATOR_SIZE_DP,
                keyHorizontalPaddingDp = DEFAULT_KEY_HORIZONTAL_PADDING_DP,
                edgePaddingDp = OVERFLOW_EDGE_PADDING_DP,
                useEqualWeights = false,
                overflowScroll = true,
            )
        }
    }
}

@Composable
private fun Modifier.repeatingArrow(token: String, onKey: (String) -> Unit): Modifier {
    val send by rememberUpdatedState(onKey)
    return semantics { onClick { send(token); true } }
        .pointerInput(token) {
            detectTapGestures(onPress = {
                send(token)
                coroutineScope {
                    val repeat = launch {
                        delay(450)
                        while (true) {
                            send(token)
                            delay(70)
                        }
                    }
                    tryAwaitRelease()
                    repeat.cancel()
                }
            })
        }
}

@Composable
internal fun KeyBar(
    keys: List<String>,
    enabled: Boolean,
    docked: Boolean,
    mods: Int,
    moreKeys: List<String>?,
    onKey: (String) -> Unit,
    onDraft: () -> Unit,
    onKeyboard: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val shape = if (docked) RectangleShape else CircleShape
    var more by remember(moreKeys, enabled) { mutableStateOf(false) }
    LaunchedEffect(docked) { if (!docked) more = false }
    val hasMoreToggle = moreKeys != null
    val visibleKeys = if (more && moreKeys != null) moreKeys else keys
    val itemCount = visibleKeys.size + if (hasMoreToggle) 1 else 0
    val scrollState = rememberScrollState()
    val keyTextStyle = remember {
        TextStyle(
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            lineHeight = 16.sp,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
        )
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(if (docked) 0.dp else 10.dp)
            .height(if (docked) 44.dp else 50.dp)
            .alpha(if (enabled) 1f else .45f)
            .clip(shape)
            .background(colors.panel)
            .border(1.dp, colors.lineStrong, shape)
            .padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Draw exact 38 dp circular end buttons directly so M3 IconButton's 48 dp minimum touch target
        // does not expand the background circle into the adjacent key strip or outer capsule border.
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(colors.raised)
                .clickable(enabled = enabled, role = Role.Button, onClick = onDraft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(RunnerIcons.Edit, stringResource(R.string.terminal_draft_label), Modifier.size(18.dp), tint = colors.fg)
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            val layout = KeyBarStripLayout.resolve(
                availableWidthDp = maxWidth.value,
                itemCount = itemCount,
                scrollable = !more,
            )
            val rowModifier = when {
                more -> Modifier
                    .fillMaxWidth()
                    .padding(horizontal = layout.edgePaddingDp.dp)
                layout.overflowScroll -> Modifier
                    .fillMaxWidth()
                    .padding(horizontal = layout.edgePaddingDp.dp)
                    .horizontalScroll(scrollState)
                else -> Modifier
                    .horizontalScroll(scrollState)
                    .widthIn(min = maxWidth)
            }
            val rowArrangement = if (layout.overflowScroll) {
                Arrangement.spacedBy(KeyBarStripLayout.OVERFLOW_ITEM_SPACING_DP.dp)
            } else {
                Arrangement.SpaceEvenly
            }
            Row(
                modifier = rowModifier,
                horizontalArrangement = rowArrangement,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                visibleKeys.forEach { token ->
                    val modifierFlag = when (token) {
                        "ctrl" -> CTRL
                        "alt" -> ALT
                        else -> 0
                    }
                    val armed = modifierFlag != 0 && (mods and modifierFlag) != 0
                    val iconSpec = KEY_BAR_ICONS[token]
                    val keySize = if (layout.useEqualWeights) {
                        Modifier.weight(1f)
                    } else {
                        Modifier.defaultMinSize(minWidth = layout.slotWidthDp.dp)
                    }
                    val repeat = more && enabled && token in REPEATING_ARROW_TOKENS
                    Box(
                        modifier = keySize
                            .height(38.dp)
                            .clip(RoundedCornerShape(19.dp))
                            .background(if (armed) colors.accentTint else Color.Transparent)
                            .then(
                                if (repeat) Modifier.repeatingArrow(token, onKey)
                                else Modifier.clickable(enabled = enabled) { onKey(token) }
                            )
                            .padding(horizontal = layout.keyHorizontalPaddingDp.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (iconSpec != null) {
                            Icon(iconSpec.icon, stringResource(iconSpec.contentDescriptionRes), Modifier.size(18.dp), tint = colors.fg)
                        } else {
                            Text(
                                text = token,
                                color = if (armed) colors.accent else colors.fg,
                                style = keyTextStyle,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                if (hasMoreToggle) {
                    val moreSlotSize = if (layout.useEqualWeights) {
                        Modifier.weight(1f)
                    } else {
                        Modifier.width(layout.slotWidthDp.dp)
                    }
                    Box(
                        modifier = moreSlotSize
                            .height(38.dp)
                            .clip(RoundedCornerShape(19.dp))
                            .toggleable(value = more, enabled = enabled, role = Role.Button) { more = it },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(layout.moreIndicatorSizeDp.dp)
                                .clip(CircleShape)
                                .background(if (more) colors.accentTint else Color.Transparent),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                RunnerIcons.MoreHoriz,
                                stringResource(R.string.terminal_key_more),
                                Modifier.size(18.dp),
                                tint = if (more) colors.accent else colors.fg,
                            )
                        }
                    }
                }
            }
        }
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(if (docked) colors.raised else colors.accentTint)
                .clickable(enabled = enabled, role = Role.Button, onClick = onKeyboard),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                RunnerIcons.Keyboard,
                if (docked) stringResource(R.string.terminal_keyboard_hide) else stringResource(R.string.terminal_keyboard_show),
                Modifier.size(18.dp),
                tint = if (docked) colors.fg else colors.accent,
            )
        }
    }
}
