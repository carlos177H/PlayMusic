package com.mochyy.mochymusic.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.constants.OfflineModeKey
import com.mochyy.mochymusic.core.updater.UpdateState
import com.mochyy.mochymusic.playback.SmartDownloadsKey
import com.mochyy.mochymusic.ui.component.SubSettingsScaffold
import com.mochyy.mochymusic.ui.component.LocalZoomOutOverlayState
import com.mochyy.mochymusic.ui.screens.settings.storage.MediaDownloadsRoute
import com.mochyy.mochymusic.ui.screens.settings.storage.StorageRoute
import com.mochyy.mochymusic.ui.screens.settings.storage.StorageActionButton
import com.mochyy.mochymusic.ui.screens.update.showUpdateSheet
import com.mochyy.mochymusic.utils.rememberPreference

@Composable
internal fun QuickSettingsScreen(navController: NavController) {
    val (offline, setOffline) = rememberPreference(OfflineModeKey, false)
    val (smart, setSmart) = rememberPreference(SmartDownloadsKey, false)
    val updateSheet = LocalZoomOutOverlayState.current
    SubSettingsScaffold(
        title = stringResource(R.string.playmusic_quick_settings),
        onBack = { navController.navigateUp() },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            QuickSettingSwitch(stringResource(R.string.playmusic_offline), null, offline, setOffline)
            QuickSettingSwitch(
                stringResource(R.string.playmusic_smart_download),
                stringResource(R.string.playmusic_smart_download_detail),
                smart,
                setSmart,
            )
            StorageActionButton(
                label = stringResource(R.string.playmusic_download_files),
                onClick = { navController.navigate(MediaDownloadsRoute) },
            )
            StorageActionButton(
                label = stringResource(R.string.storage),
                onClick = { navController.navigate(StorageRoute) },
            )
            StorageActionButton(
                label = stringResource(R.string.update_check_for_update),
                onClick = { updateSheet.showUpdateSheet(UpdateState.Checking, forceInitialCheck = true) },
            )
            StorageActionButton(
                label = stringResource(R.string.playmusic_all_settings),
                onClick = { navController.navigate(SettingsListRoute) },
            )
        }
    }
}

@Composable
private fun QuickSettingSwitch(label: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(
            modifier = Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.titleMedium)
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked, onCheckedChange = null)
        }
    }
}
