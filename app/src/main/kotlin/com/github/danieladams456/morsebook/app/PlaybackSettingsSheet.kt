package com.github.danieladams456.morsebook.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.danieladams456.morsebook.SynthesisOptions
import com.github.danieladams456.morsebook.TONE_HZ_RANGE
import com.github.danieladams456.morsebook.WPM_RANGE
import com.github.danieladams456.morsebook.app.playback.PlaybackTextMode
import com.github.danieladams456.morsebook.app.ui.MorsebookIcons
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal const val PLAYBACK_SETTINGS_SHEET_TEST_TAG = "playback-settings-sheet"
internal const val STEPPER_REPEAT_INITIAL_DELAY_MS = 400L
internal const val STEPPER_REPEAT_INTERVAL_MS = 80L
internal const val TONE_STEP_HZ = 10

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaybackSettingsSheet(
    settings: SynthesisOptions,
    textMode: PlaybackTextMode,
    onAdjustSettings: (wpmDelta: Int, toneDelta: Int) -> Unit,
    onSelectTextMode: (PlaybackTextMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.outline)
        },
    ) {
        // ModalBottomSheet renders in a separate Android Dialog window whose Compose root
        // does not inherit LibraryBrowser's testTagsAsResourceId flag.
        PlaybackSettingsSheetContent(
            settings = settings,
            textMode = textMode,
            onAdjustSettings = onAdjustSettings,
            onSelectTextMode = onSelectTextMode,
            modifier = Modifier.semantics { testTagsAsResourceId = true },
        )
    }
}

@Composable
internal fun PlaybackSettingsSheetContent(
    settings: SynthesisOptions,
    textMode: PlaybackTextMode,
    onAdjustSettings: (wpmDelta: Int, toneDelta: Int) -> Unit,
    onSelectTextMode: (PlaybackTextMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp)
            .testTag(PLAYBACK_SETTINGS_SHEET_TEST_TAG),
    ) {
        Text(
            text = "Playback settings",
            style = MaterialTheme.typography.headlineSmall.copy(
                fontSize = 18.sp,
                lineHeight = 24.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .padding(bottom = 16.dp)
                .semantics { heading() },
        )

        StepperSettingRow(
            label = "CW speed",
            valueText = "${settings.wpm} WPM",
            decreaseDescription = "Decrease CW speed",
            increaseDescription = "Increase CW speed",
            canDecrease = settings.wpm > WPM_RANGE.first,
            canIncrease = settings.wpm < WPM_RANGE.last,
            onDecrease = { onAdjustSettings(-1, 0) },
            onIncrease = { onAdjustSettings(1, 0) },
        )

        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant,
            modifier = Modifier.padding(vertical = 8.dp),
        )

        StepperSettingRow(
            label = "Sidetone",
            valueText = "${settings.toneHz} Hz",
            decreaseDescription = "Decrease Sidetone",
            increaseDescription = "Increase Sidetone",
            canDecrease = settings.toneHz > TONE_HZ_RANGE.first,
            canIncrease = settings.toneHz < TONE_HZ_RANGE.last,
            onDecrease = { onAdjustSettings(0, -TONE_STEP_HZ) },
            onIncrease = { onAdjustSettings(0, TONE_STEP_HZ) },
        )

        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant,
            modifier = Modifier.padding(vertical = 8.dp),
        )

        ReadingTextModeRow(
            textMode = textMode,
            onSelectTextMode = onSelectTextMode,
        )
    }
}

@Composable
private fun StepperSettingRow(
    label: String,
    valueText: String,
    decreaseDescription: String,
    increaseDescription: String,
    canDecrease: Boolean,
    canIncrease: Boolean,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    val stepperControls = @Composable {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            RepeatingStepperButton(
                icon = MorsebookIcons.Minus,
                contentDescription = decreaseDescription,
                enabled = canDecrease,
                onStep = onDecrease,
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier
                    .widthIn(min = 68.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            RepeatingStepperButton(
                icon = MorsebookIcons.Add,
                contentDescription = increaseDescription,
                enabled = canIncrease,
                onStep = onIncrease,
            )
        }
    }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stackVertically = maxWidth < 300.dp || fontScale > 1.35f
        if (stackVertically) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Box(Modifier.align(Alignment.End)) {
                    stepperControls()
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f, fill = false).padding(end = 8.dp),
                )
                stepperControls()
            }
        }
    }
}

@Composable
private fun RepeatingStepperButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onStep: () -> Unit,
) {
    val currentOnStep by rememberUpdatedState(onStep)
    val interactionSource = remember { MutableInteractionSource() }
    val repeatedDuringPress = remember { AtomicBoolean(false) }
    val repeatJobRef = remember { AtomicReference<Job?>(null) }

    LaunchedEffect(interactionSource, enabled) {
        if (!enabled) {
            repeatJobRef.getAndSet(null)?.cancel()
            repeatedDuringPress.set(false)
            return@LaunchedEffect
        }
        try {
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> {
                        repeatJobRef.getAndSet(null)?.cancel()
                        repeatedDuringPress.set(false)
                        repeatJobRef.set(
                            launch {
                                delay(STEPPER_REPEAT_INITIAL_DELAY_MS)
                                repeatedDuringPress.set(true)
                                while (isActive) {
                                    currentOnStep()
                                    delay(STEPPER_REPEAT_INTERVAL_MS)
                                }
                            },
                        )
                    }
                    is PressInteraction.Release -> {
                        repeatJobRef.getAndSet(null)?.cancel()
                    }
                    is PressInteraction.Cancel -> {
                        repeatJobRef.getAndSet(null)?.cancel()
                        repeatedDuringPress.set(false)
                    }
                }
            }
        } finally {
            repeatJobRef.getAndSet(null)?.cancel()
        }
    }

    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClickLabel = contentDescription,
                onClick = {
                    repeatJobRef.getAndSet(null)?.cancel()
                    if (!repeatedDuringPress.getAndSet(false)) {
                        currentOnStep()
                    }
                },
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.size(36.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MorsebookTheme.colors.mutedText.copy(alpha = 0.45f)
                    },
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun ReadingTextModeRow(
    textMode: PlaybackTextMode,
    onSelectTextMode: (PlaybackTextMode) -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        val stackRow = maxWidth < 310.dp || fontScale > 1.25f
        val stackOptions = fontScale >= 1.5f || maxWidth < 280.dp
        if (stackRow) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Reading text",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                ReadingTextModeSelector(
                    textMode = textMode,
                    onSelectTextMode = onSelectTextMode,
                    vertical = stackOptions,
                    modifier = if (stackOptions) Modifier.fillMaxWidth() else Modifier.align(Alignment.End),
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Reading text",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                ReadingTextModeSelector(
                    textMode = textMode,
                    onSelectTextMode = onSelectTextMode,
                )
            }
        }
    }
}

@Composable
private fun ReadingTextModeSelector(
    textMode: PlaybackTextMode,
    onSelectTextMode: (PlaybackTextMode) -> Unit,
    modifier: Modifier = Modifier,
    vertical: Boolean = false,
) {
    val fontScale = LocalDensity.current.fontScale
    val compactPadding = if (fontScale > 1.35f) 8.dp else 11.dp
    val options = remember {
        listOf(
            PlaybackTextMode.FullText to "Full",
            PlaybackTextMode.CompletedWords to "Completed",
            PlaybackTextMode.Hidden to "Hidden",
        )
    }
    val renderOption: @Composable (PlaybackTextMode, String, Modifier) -> Unit = { mode, label, optionModifier ->
        val selected = mode == textMode
        val shape = RoundedCornerShape(8.dp)
        Box(
            modifier = optionModifier
                .clip(shape)
                .background(
                    color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                    shape = shape,
                )
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = { onSelectTextMode(mode) },
                )
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .padding(horizontal = compactPadding, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier,
    ) {
        if (vertical) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup()
                    .padding(3.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                options.forEach { (mode, label) ->
                    renderOption(mode, label, Modifier.fillMaxWidth())
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .selectableGroup()
                    .padding(3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                options.forEach { (mode, label) ->
                    renderOption(mode, label, Modifier)
                }
            }
        }
    }
}
