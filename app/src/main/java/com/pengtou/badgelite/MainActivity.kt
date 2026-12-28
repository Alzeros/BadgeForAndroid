package com.pengtou.badgelite

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.pengtou.badgelite.data.storage.AppThemeMode
import com.pengtou.badgelite.ui.BadgeViewModel
import com.pengtou.badgelite.ui.screens.MainScaffold
import com.pengtou.badgelite.ui.theme.BadgeTheme
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    private enum class PendingBleRequest { SCAN, RECONNECT }

    private val viewModel: BadgeViewModel by viewModels()
    private var pendingBleRequest = PendingBleRequest.SCAN
    private var pendingInstallFile: File? = null
    private var pendingCameraFile: File? = null
    private var pendingCameraUri: Uri? = null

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

    private val cameraLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { ok ->
        val uri = pendingCameraUri
        val file = pendingCameraFile
        pendingCameraUri = null
        pendingCameraFile = null
        if (ok && uri != null) {
            viewModel.loadCropFromUri(uri)
        } else {
            file?.let { runCatching { it.delete() } }
            viewModel.note("未拍摄照片")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingBleRequest = savedInstanceState?.getString(STATE_PENDING_BLE)
            ?.let { name -> PendingBleRequest.entries.firstOrNull { it.name == name } }
            ?: PendingBleRequest.SCAN
        savedInstanceState?.getString(STATE_PENDING_CAMERA_PATH)?.let { path ->
            val file = File(path)
            pendingCameraFile = file
            pendingCameraUri = runCatching {
                FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            }.getOrNull()
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
        )

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.toasts.collect { msg ->
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.installRequests.collect { file -> requestInstall(file) }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.shareRequests.collect { req -> shareImageFile(req.file, req.title) }
            }
        }

        setContent {
            val state by viewModel.ui.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val darkTheme = when (state.themeMode) {
                AppThemeMode.SYSTEM -> systemDark
                AppThemeMode.LIGHT -> false
                AppThemeMode.DARK -> true
            }
            DisposableEffect(darkTheme) {
                val barStyle = if (darkTheme) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, LIGHT_MODE_DARK_SCRIM)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle
                )
                onDispose {}
            }
            BadgeTheme(darkTheme = darkTheme) {
                MainScaffold(
                    vm = viewModel,
                    onRequestBleScan = { requestBlePermissionsAndScan() },
                    onRequestBleReconnect = { requestBleReconnect() },
                    onPickPhoto = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onTakePhoto = { launchCameraCapture() },
                    onOpenAppSettings = { openAppSettings() }
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PENDING_BLE, pendingBleRequest.name)
        pendingCameraFile?.let { outState.putString(STATE_PENDING_CAMERA_PATH, it.absolutePath) }
    }

    override fun onStart() {
        super.onStart()
        viewModel.onForeground()
    }

    override fun onResume() {
        super.onResume()
        val pending = pendingInstallFile ?: return
        pendingInstallFile = null
        if (packageManager.canRequestPackageInstalls()) {
            launchInstaller(pending)
        } else {
            viewModel.note("未开启安装权限，请在「检查更新」中重新下载安装")
        }
    }

    override fun onStop() {
        super.onStop()
        viewModel.onBackground()
    }

    private fun requestInstall(file: File) {
        if (!file.exists()) {
            viewModel.note("安装包不存在，请重新下载")
            return
        }
        if (!packageManager.canRequestPackageInstalls()) {
            pendingInstallFile = file
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Throwable) {
                pendingInstallFile = null
                viewModel.note("请在系统设置中允许安装未知应用后重试")
            }
            return
        }
        launchInstaller(file)
    }

    private fun launchInstaller(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                clipData = ClipData.newRawUri("apk", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (_: Throwable) {
            viewModel.note("无法调起安装，请稍后重试")
        }
    }

    private fun launchCameraCapture() {
        try {
            val dir = File(cacheDir, "camera").apply { mkdirs() }
            dir.listFiles()?.forEach { old ->
                if (old.isFile) runCatching { old.delete() }
            }
            val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            pendingCameraFile = file
            pendingCameraUri = uri
            cameraLauncher.launch(uri)
        } catch (_: Throwable) {
            pendingCameraFile = null
            pendingCameraUri = null
            viewModel.note("无法打开相机，请检查设备相机支持")
        }
    }

    private fun shareImageFile(file: File, title: String) {
        if (!file.isFile) {
            viewModel.note("分享图片不存在，请重试")
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = if (file.extension.equals("gif", ignoreCase = true)) "image/gif" else "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, title)
                clipData = ClipData.newRawUri(title, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "分享吧唧作品"))
        } catch (_: Throwable) {
            viewModel.note("无法调起系统分享")
        }
    }

    private fun openAppSettings() {
        try {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
            startActivity(intent)
        } catch (_: Throwable) {
            viewModel.note("无法打开系统设置，请前往系统应用管理查看权限")
        }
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
        private const val STATE_PENDING_CAMERA_PATH = "pending_camera_path"
        private val LIGHT_MODE_DARK_SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
    }
}
