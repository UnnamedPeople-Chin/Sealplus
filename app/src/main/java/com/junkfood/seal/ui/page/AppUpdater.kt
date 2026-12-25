package com.junkfood.seal.ui.page

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.junkfood.seal.util.PreferenceUtil
import com.junkfood.seal.util.UpdateUtil

@Composable
fun AppUpdater() {
    var pendingRelease by remember { mutableStateOf<UpdateUtil.Release?>(null) }

    LaunchedEffect(Unit) {
        if (
            !PreferenceUtil.isNetworkAvailableForDownload() || !PreferenceUtil.isAutoUpdateEnabled()
        ) {
            return@LaunchedEffect
        }
        runCatching { UpdateUtil.checkForUpdate() }
            .onSuccess { latest ->
                if (latest != null) {
                    pendingRelease = latest
                }
            }
            .onFailure { it.printStackTrace() }
    }

    pendingRelease?.let { release ->
        UpdateDialog(
            onDismissRequest = { pendingRelease = null },
            release = release,
            isUpdateAvailable = true,
        )
    }
}
