package com.skianime.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.skianime.app.data.UiStyle
import com.skianime.app.isTelevision
import com.skianime.app.ui.theme.LocalUiStyle

private val PlayerColors = darkColorScheme(
    primary = Color(0xFFFF6E9C),
    onPrimary = Color(0xFF300D1B),
    surface = Color(0xFF171118),
    onSurface = Color(0xFFFFF5F8),
    onSurfaceVariant = Color(0xFFBEB0B9),
    secondaryContainer = Color(0xFF39212E),
    onSecondaryContainer = Color(0xFFFFD9E4),
    outlineVariant = Color(0xFF3A2D36)
)

@Composable
internal fun PlayerPanel(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    PlayerPanelFrame(title, onDismiss) {
        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).focusGroup(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
    }
}

@Composable
internal fun PlayerPanelFrame(
    title: String,
    onDismiss: () -> Unit,
    focusClose: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val closeFocus = remember { FocusRequester() }
    val closeInteraction = remember { MutableInteractionSource() }
    val closeFocused by closeInteraction.collectIsFocusedAsState()
    val isTv = LocalContext.current.isTelevision()
    val glass = LocalUiStyle.current == UiStyle.GLASS
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        MaterialTheme(colorScheme = PlayerColors) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (glass) 0.28f else 0.4f))
                        .focusProperties { canFocus = false }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss
                        )
                        .semantics { invisibleToUser() }
                )
                Surface(
                    modifier = Modifier.align(Alignment.CenterEnd).safeDrawingPadding()
                        .padding(12.dp).widthIn(max = 480.dp).fillMaxWidth().fillMaxHeight(),
                    shape = RoundedCornerShape(24.dp),
                    color = if (glass) MaterialTheme.colorScheme.surface.copy(alpha = 0.88f)
                        else MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        1.dp,
                        if (glass) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                        else MaterialTheme.colorScheme.outlineVariant
                    ),
                    shadowElevation = 8.dp
                ) {
                    Column(Modifier.padding(16.dp).focusGroup().semantics { paneTitle = title }) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "PLAYER",
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Text(
                                    title,
                                    style = MaterialTheme.typography.titleLarge,
                                    modifier = Modifier.semantics { heading() }
                                )
                            }
                            IconButton(
                                onClick = onDismiss,
                                interactionSource = closeInteraction,
                                modifier = Modifier.focusRequester(closeFocus)
                                    .border(2.dp, if (closeFocused) PlayerColors.primary else Color.Transparent, CircleShape)
                                    .background(Color.White.copy(alpha = 0.06f), CircleShape)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Close $title")
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        content()
                    }
                }
            }
        }
        LaunchedEffect(focusClose) {
            if (isTv && focusClose) closeFocus.requestFocus()
        }
    }
}

@Composable
internal fun PlayerPanelRow(
    label: String,
    detail: String? = null,
    selected: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {
        if (selected) Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(20.dp))
    }
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val scale by animateFloatAsState(if (pressed) 0.98f else 1f, tween(100), label = "player-row-press")
    LaunchedEffect(focused) {
        if (focused) bringIntoViewRequester.bringIntoView()
    }
    Surface(
        onClick = onClick,
        interactionSource = interaction,
        shape = RoundedCornerShape(16.dp),
        color = if (selected || focused) MaterialTheme.colorScheme.secondaryContainer
            else Color.White.copy(alpha = 0.035f),
        border = BorderStroke(
            if (focused) 2.dp else 1.dp,
            if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = modifier.fillMaxWidth().bringIntoViewRequester(bringIntoViewRequester)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .semantics {
                this.selected = selected
                role = Role.Button
            }
    ) {
        Row(
            modifier = Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyLarge)
                if (!detail.isNullOrBlank()) {
                    Text(
                        detail,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            trailing()
        }
    }
}
