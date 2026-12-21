package com.pengtou.badgelite

import android.Manifest
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.pengtou.badgelite.ui.BadgeViewModel
import com.pengtou.badgelite.ui.screens.MainScaffold
import com.pengtou.badgelite.ui.theme.BadgeTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private enum class PendingBleRequest { SCAN, RECONNECT }

    private val viewModel: BadgeViewModel by viewModels()
    private var pendingBleRequest = PendingBleRequest.SCAN

    private val blePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results.isNotEmpty() && results.values.all { it }
        val request = pendingBleRequest
        pendingBleRequest = PendingBleRequest.SCAN
        if (granted) {
            when (request) {
                PendingBleRequest.RECONNECT -> viewModel.ble.reconnect()
                PendingBleRequest.SCAN -> viewModel.startBleScanAfterPermission()
            }
        } else {
            viewModel.onBlePermissionDenied()
        }
    }

    private val photoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) viewModel.loadCropFromUri(uri)
        else viewModel.note("未选择图片")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingBleRequest = savedInstanceState?.getString(STATE_PENDING_BLE)
            ?.let { name -> PendingBleRequest.entries.firstOrNull { it.name == name } }
            ?: PendingBleRequest.SCAN
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.toasts.collect { msg ->
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }

        setContent {
            BadgeTheme {
                MainScaffold(
                    vm = viewModel,
                    onRequestBleScan = { requestBlePermissionsAndScan() },
                    onRequestBleReconnect = { requestBleReconnect() },
                    onPickPhoto = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PENDING_BLE, pendingBleRequest.name)
    }

    override fun onStart() {
        super.onStart()
        viewModel.onForeground()
    }

    override fun onStop() {
        super.onStop()
        viewModel.onBackground()
    }

    private fun requestBlePermissionsAndScan() {
        requestBlePermissions(PendingBleRequest.SCAN)
    }

    private fun requestBleReconnect() {
        if (viewModel.ble.hasBlePermissions()) {
            viewModel.ble.reconnect()
        } else {
            requestBlePermissions(PendingBleRequest.RECONNECT)
        }
    }

    private fun requestBlePermissions(request: PendingBleRequest) {
        pendingBleRequest = request
        blePermissionLauncher.launch(requiredBlePermissions())
    }

    // Keep in sync with BadgeBleManager.hasBlePermissions() and AndroidManifest declarations.
    private fun requiredBlePermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    companion object {
        private const val STATE_PENDING_BLE = "pending_ble_request"
    }
}
