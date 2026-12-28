package com.pulse.rune.core.ui.routes.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.PermanentDrawerSheet
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.pulse.rune.core.ui.R
import kotlinx.coroutines.launch

// Below this width the drawer is a modal sheet opened from the top bar; from
// MEDIUM up there is room for permanent navigation: an icon rail first, then a
// full drawer with titles once the window is EXPANDED (Material width classes).
private const val MEDIUM_WIDTH_DP = 600
private const val EXPANDED_WIDTH_DP = 840

private data class NavTarget(
    val label: Int,
    val icon: ImageVector,
    val selected: Boolean = false,
    val showWarning: Boolean = false,
    val onClick: () -> Unit,
)

@Composable
fun HomeScreenDrawer(
    navigateToSetting: () -> Unit,
    navigateToAbout: () -> Unit,
    navigateToOss: () -> Unit,
    showBackupWarning: Boolean = false,
    // openDrawer is null when navigation is permanently visible (tablets), so
    // the caller can drop its menu button.
    content: @Composable (modifier: Modifier, openDrawer: (() -> Unit)?) -> Unit
) {
    val widthDp = LocalConfiguration.current.screenWidthDp
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()
    val closeDrawer: () -> Unit = { coroutineScope.launch { drawerState.close() } }

    fun targets(onHome: () -> Unit) = listOf(
        NavTarget(R.string.home, Icons.Outlined.Home, selected = true, onClick = onHome),
        NavTarget(R.string.settings, Icons.Outlined.Settings, showWarning = showBackupWarning, onClick = navigateToSetting),
        NavTarget(R.string.about, Icons.Outlined.Info, onClick = navigateToAbout),
        NavTarget(R.string.open_source_licenses, Icons.AutoMirrored.Outlined.Article, onClick = navigateToOss),
    )

    when {
        widthDp >= EXPANDED_WIDTH_DP -> PermanentNavigationDrawer(drawerContent = {
            PermanentDrawerSheet(Modifier.width(280.dp)) { DrawerItems(targets {}) }
        }) { content(Modifier, null) }

        widthDp >= MEDIUM_WIDTH_DP -> Row(Modifier.fillMaxSize()) {
            NavigationRail(header = { RailHeader() }) {
                Spacer(Modifier.height(8.dp))
                targets {}.forEach { target ->
                    val title = stringResource(target.label)
                    NavigationRailItem(
                        selected = target.selected,
                        onClick = target.onClick,
                        icon = {
                            BadgedBox(badge = {
                                if (target.showWarning) Badge(containerColor = MaterialTheme.colorScheme.error)
                            }) { Icon(target.icon, contentDescription = title) }
                        },
                        label = null,
                    )
                }
            }
            Box(Modifier.weight(1f)) { content(Modifier, null) }
        }

        else -> ModalNavigationDrawer(drawerState = drawerState, drawerContent = {
            ModalDrawerSheet { DrawerItems(targets(onHome = closeDrawer)) }
        }) {
            content(Modifier) { coroutineScope.launch { drawerState.open() } }
        }
    }
}

@Composable
private fun DrawerItems(targets: List<NavTarget>) {
    DrawerHeader()
    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
    targets.forEach { target ->
        NavigationDrawerItem(
            label = { Text(stringResource(target.label)) },
            icon = { Icon(target.icon, contentDescription = null) },
            badge = if (target.showWarning) {
                {
                    Icon(
                        Icons.Outlined.Warning,
                        contentDescription = stringResource(R.string.backup_not_linked_drawer_description),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            } else null,
            selected = target.selected,
            onClick = target.onClick,
            modifier = Modifier.padding(horizontal = 12.dp)
        )
    }
}

@Composable
private fun RailHeader() {
    Box(
        modifier = Modifier
            .padding(top = 12.dp)
            .size(48.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Outlined.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimaryContainer
        )
    }
}

@Composable
private fun DrawerHeader() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 24.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
        Column(modifier = Modifier.padding(start = 16.dp)) {
            Text(
                text = stringResource(R.string.top_app_bar_title),
                style = MaterialTheme.typography.titleMedium
            )
        }
    }
}
