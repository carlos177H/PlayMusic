package com.mochyy.mochymusic.ui.menu

import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavController
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ui.component.Material3MenuItemData
import com.mochyy.mochymusic.ui.screens.settings.storage.mediaFileDownloadRoute
import com.mochyy.mochymusic.utils.youtubeIdOrNull

internal fun downloadFileMenuItem(
    id: String,
    title: String,
    video: Boolean,
    navController: NavController,
    onDismiss: () -> Unit,
): Material3MenuItemData? {
    val videoId = youtubeIdOrNull(id) ?: return null
    return Material3MenuItemData(
        title = { Text(stringResource(R.string.playmusic_download_action)) },
        icon = { Icon(painterResource(R.drawable.download), contentDescription = null) },
        onClick = {
            onDismiss()
            navController.navigate(mediaFileDownloadRoute(videoId, title, video))
        },
    )
}
