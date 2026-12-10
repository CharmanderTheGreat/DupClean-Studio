package com.example.mediadeduplicator

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.example.mediadeduplicator.ui.DeduplicatorScreen
import com.example.mediadeduplicator.ui.DeduplicatorViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: DeduplicatorViewModel by viewModels()
    private var hasMediaPermission by mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        hasMediaPermission = grants.values.all { it }
        if (hasMediaPermission) {
            viewModel.startScan()
        }
    }

    private val deleteConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onDeleteConsentResult(result.resultCode == Activity.RESULT_OK)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hasMediaPermission = checkMediaPermissions()

        setContent {
            MaterialTheme {
                val uiState by viewModel.uiState.collectAsState()

                LaunchedEffect(uiState.pendingIntentSender) {
                    val sender = uiState.pendingIntentSender
                    if (sender != null) {
                        val request = IntentSenderRequest.Builder(sender).build()
                        deleteConsentLauncher.launch(request)
                    }
                }

                DeduplicatorScreen(
                    uiState = uiState,
                    hasMediaPermission = hasMediaPermission,
                    onRequestPermission = { requestMediaPermissions() },
                    onStartScan = { viewModel.startScan() },
                    onSelectStrictness = { viewModel.setStrictness(it) },
                    onSelectFilter = { viewModel.setFilter(it) },
                    onToggleItem = { viewModel.toggleSelection(it) },
                    onPromoteOriginal = { groupId, uri -> viewModel.promoteItemAsOriginal(groupId, uri) },
                    onSelectGroupDuplicates = { viewModel.selectAllDuplicatesInGroup(it) },
                    onSelectScreenshotsOnly = { viewModel.selectAllScreenshotsOnly() },
                    onOpenCompareDialog = { viewModel.openSideBySideCompare(it) },
                    onCloseCompareDialog = { viewModel.closeSideBySideCompare() },
                    onToggleExcludedFolder = { viewModel.toggleExcludedFolder(it) },
                    onAddCustomExcludedFolder = { viewModel.addCustomExcludedFolder(it) },
                    onDeleteSelected = { viewModel.requestDeleteSelected() }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        hasMediaPermission = checkMediaPermissions()
    }

    private fun requiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun checkMediaPermissions(): Boolean {
        return requiredPermissions().all { perm ->
            ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestMediaPermissions() {
        permissionLauncher.launch(requiredPermissions())
    }
}
