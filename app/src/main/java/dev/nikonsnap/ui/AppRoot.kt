package dev.nikonsnap.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import dev.nikonsnap.camera.SessionState
import dev.nikonsnap.ui.theme.NikonsnapTheme

private enum class Tab(val label: String, val icon: ImageVector) {
    Connect("连接", Icons.Filled.Home),
    Gallery("相册", Icons.Filled.PhotoLibrary),
    Transfers("传输", Icons.Filled.CloudDownload),
}

/** App shell: three tabs + error snackbar. */
@Composable
fun AppRoot(viewModel: MainViewModel, onRequestPermissions: () -> Unit = {}) {
    val uiState by viewModel.uiState.collectAsState()
    var currentTab by rememberSaveable { mutableStateOf(Tab.Connect) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(uiState.errorMessage) {
        uiState.errorMessage?.let {
            snackbar.showSnackbar(it)
            viewModel.clearError()
        }
    }

    NikonsnapTheme {
        Scaffold(
            bottomBar = {
                NavigationBar {
                    Tab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = currentTab == tab,
                            onClick = { currentTab = tab },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            // Apply the scaffold's system-bar insets so content never overlaps
            // the status bar / navigation bar (edge-to-edge).
            Box(Modifier.fillMaxSize().padding(padding)) {
                when (currentTab) {
                    Tab.Connect -> ConnectScreen(
                        wifiSsid = uiState.wifiSsid,
                        onWifi = uiState.onWifi,
                        onCameraNetwork = uiState.onCameraNetwork,
                        sessionState = uiState.sessionState,
                        battery = uiState.battery,
                        connecting = uiState.connectingInProgress ||
                            uiState.sessionState is SessionState.Connecting ||
                            uiState.sessionState is SessionState.Discovering,
                        onConnect = viewModel::connect,
                        onDisconnect = viewModel::disconnect,
                        onReconnect = viewModel::reconnectCamera,
                        onOpenWifiSettings = viewModel::openWifiSettings,
                    )
                    Tab.Gallery -> {
                        // Swipe-back inside a folder navigates up one level;
                        // only the gallery root (and other top-level tabs)
                        // lets the system back gesture leave the app.
                        BackHandler(enabled = uiState.folderPath.isNotEmpty()) {
                            viewModel.goUp()
                        }
                        GalleryScreen(
                        session = viewModel.session,
                        objects = uiState.objects,
                        folders = uiState.folders,
                        folderPath = uiState.folderPath,
                        loading = uiState.folderLoading,
                        storages = uiState.storages,
                        downloadedHandles = uiState.transfers
                            .filter { it.status == dev.nikonsnap.data.TransferJob.STATUS_DONE }
                            .map { it.handle }
                            .toSet(),
                        connected = uiState.sessionState is SessionState.Connected,
                        onDownloadSelected = { selected ->
                            selected.forEach(viewModel::download)
                            currentTab = Tab.Transfers
                        },
                        onRefresh = viewModel::refreshObjects,
                        onEnterFolder = viewModel::enterFolder,
                        onGoUp = viewModel::goUp,
                        onGoRoot = viewModel::goToRoot,
                        )
                    }
                    Tab.Transfers -> TransferScreen(
                        transfers = uiState.transfers,
                        onRetry = viewModel::retryTransfer,
                        onCancel = viewModel::cancelTransfer,
                    )
                }
            }
        }
    }
}
