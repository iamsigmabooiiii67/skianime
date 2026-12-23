package com.skianime.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skianime.app.R
import com.skianime.app.data.UiStyle
import com.skianime.app.ui.theme.AppMotion
import com.skianime.app.ui.theme.LocalDeviceProfile
import com.skianime.app.ui.theme.LocalUiStyle

private data class NavigationDestination(val route: String, val label: String, val icon: Int)

private val destinations = listOf(
    NavigationDestination("home", "Home", R.drawable.ic_nav_home),
    NavigationDestination("catalog", "Catalogue", R.drawable.ic_nav_catalogue),
    NavigationDestination("calendar", "Calendar", R.drawable.ic_nav_calendar),
    NavigationDestination("search", "Search", R.drawable.ic_nav_search),
    NavigationDestination("settings", "Settings", R.drawable.ic_nav_settings)
)

internal fun isTopLevelRoute(route: String?): Boolean = destinations.any { it.route == route }

@Composable
internal fun AppNavigation(route: String?, rail: Boolean, onNavigate: (String) -> Unit) {
    val glass = LocalUiStyle.current == UiStyle.GLASS
    val surfaceBorder = BorderStroke(
        1.dp,
        if (glass) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant
    )
    if (rail) {
        Surface(
            modifier = Modifier.fillMaxHeight().safeDrawingPadding().padding(10.dp).width(88.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = surfaceBorder
        ) {
            BoxWithConstraints {
                val compact = maxHeight < 400.dp
                val showBrand = maxHeight >= 480.dp
                Column(
                    modifier = Modifier.fillMaxSize()
                        .then(
                            if (glass) Modifier.background(
                                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.10f), Color.Transparent))
                            ) else Modifier
                        )
                        .padding(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (showBrand) {
                        Box(Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                painterResource(R.drawable.ic_brand_mark),
                                contentDescription = "Skianime",
                                tint = Color.Unspecified,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(if (compact) 0.dp else 8.dp)
                    ) {
                        destinations.forEach { destination ->
                            NavigationTile(
                                destination = destination,
                                active = route == destination.route,
                                compact = compact,
                                onClick = { onNavigate(destination.route) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }
        return
    }

    Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = surfaceBorder,
            shadowElevation = if (glass) 10.dp else 6.dp
        ) {
            Row(
                modifier = Modifier.fillMaxWidth()
                    .then(
                        if (glass) Modifier.background(
                            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.10f), Color.Transparent))
                        ) else Modifier
                    )
                    .padding(6.dp).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                destinations.forEach { destination ->
                    NavigationTile(
                        destination = destination,
                        active = route == destination.route,
                        compact = false,
                        onClick = { onNavigate(destination.route) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun NavigationTile(
    destination: NavigationDestination,
    active: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val constrained = LocalDeviceProfile.current.constrained
    val background = if (active || focused) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent
    val tint = if (active || focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val animated = if (constrained) modifier else {
        val pressed by interaction.collectIsPressedAsState()
        val scale by animateFloatAsState(
            if (pressed) 0.94f else 1f,
            spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
            label = "navigation-press"
        )
        modifier.graphicsLayer { scaleX = scale; scaleY = scale }
    }
    Surface(
        onClick = onClick,
        interactionSource = interaction,
        shape = RoundedCornerShape(21.dp),
        color = if (constrained) background else animateColorAsState(background, tween(AppMotion.FastMs), label = "navigation-background").value,
        contentColor = if (constrained) tint else animateColorAsState(tint, tween(AppMotion.FastMs), label = "navigation-tint").value,
        border = if (focused) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = animated.heightIn(min = if (compact) 48.dp else 62.dp)
            .semantics { selected = active; role = Role.Tab }
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 2.dp, vertical = if (compact) 3.dp else 7.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
        ) {
            Icon(
                painterResource(destination.icon),
                contentDescription = null,
                modifier = Modifier.size(if (compact) 20.dp else 23.dp)
            )
            Text(
                text = destination.label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 10.sp,
                    letterSpacing = 0.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
