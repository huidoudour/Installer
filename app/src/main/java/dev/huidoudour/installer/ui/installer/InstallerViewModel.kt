package dev.huidoudour.installer.ui.installer

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.huidoudour.installer.R
import dev.huidoudour.installer.auth.Authorizer
import dev.huidoudour.installer.auth.InstallDispatcher
import dev.huidoudour.installer.auth.InstallUserOptions
import dev.huidoudour.installer.auth.PrivilegeHelper
import dev.huidoudour.installer.auth.SmartAuthorizer
import dev.huidoudour.installer.install.InstallCacheCleaner
import dev.huidoudour.installer.install.PackageInfoHelper
import dev.huidoudour.installer.install.XapkInstaller
import dev.huidoudour.installer.util.LogManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume

/**
 * InstallerScreen ViewModel
 */
class InstallerViewModel(application: Application) : AndroidViewModel(application) {

    private val context: Context get() = getApplication()

    private val prefs: SharedPreferences = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)

    // 状态 - 使用 StateFlow 供 Compose 观察
    private val _privilegeStatus = MutableStateFlow(PrivilegeHelper.PrivilegeStatus.NOT_RUNNING)
    val privilegeStatus: StateFlow<PrivilegeHelper.PrivilegeStatus> = _privilegeStatus.asStateFlow()

    private val _privilegeMode = MutableStateFlow(PrivilegeHelper.getCurrentMode(context))
    val privilegeMode: StateFlow<PrivilegeHelper.PrivilegeMode> = _privilegeMode.asStateFlow()

    // 全局开关（分开）：是否使用 Shizuku / Dhizuku 特权安装（关闭后该项安装一律走系统安装器）
    private val _useShizuku = MutableStateFlow(PrivilegeHelper.isShizukuEnabled(context))
    val useShizuku: StateFlow<Boolean> = _useShizuku.asStateFlow()

    private val _useDhizuku = MutableStateFlow(PrivilegeHelper.isDhizukuEnabled(context))
    val useDhizuku: StateFlow<Boolean> = _useDhizuku.asStateFlow()

    private val _selectedFilePath = MutableStateFlow<String?>(null)

    private val _selectedFileName = MutableStateFlow<String?>(null)
    val selectedFileName: StateFlow<String?> = _selectedFileName.asStateFlow()

    private val _fileType = MutableStateFlow<String?>(null)
    val fileType: StateFlow<String?> = _fileType.asStateFlow()

    private val _isXapkFile = MutableStateFlow(false)

    private val _isInstallEnabled = MutableStateFlow(false)
    val isInstallEnabled: StateFlow<Boolean> = _isInstallEnabled.asStateFlow()

    private val _isInstalling = MutableStateFlow(false)
    val isInstalling: StateFlow<Boolean> = _isInstalling.asStateFlow()

    private val _installCompleted = MutableStateFlow(false)
    val installCompleted: StateFlow<Boolean> = _installCompleted.asStateFlow()

    private val _installProgress = MutableStateFlow(0)

    // 正在把选中的安装包物化到缓存（大包耗时较长，期间安装按钮切换为加载动画）
    private val _isLoadingPackage = MutableStateFlow(false)
    val isLoadingPackage: StateFlow<Boolean> = _isLoadingPackage.asStateFlow()

    private val _enableCustomPackageName = MutableStateFlow(true)
    val enableCustomPackageName: StateFlow<Boolean> = _enableCustomPackageName.asStateFlow()

    // 是否允许安装测试包（pm install -t，仅 Shizuku 模式生效）
    private val _allowTestPackages = MutableStateFlow(false)
    val allowTestPackages: StateFlow<Boolean> = _allowTestPackages.asStateFlow()

    // 首次启动默认执行者为 shell
    private val _selectedInstallerPackage = MutableStateFlow("com.android.shell")

    private val _enableCustomRequesterPackage = MutableStateFlow(false)
    val enableCustomRequesterPackage: StateFlow<Boolean> = _enableCustomRequesterPackage.asStateFlow()

    // 首次启动默认请求者为当前应用
    private val _selectedRequesterPackage = MutableStateFlow("io.github.huidoudour.Installer")

    // 指定用户安装（仅 Shizuku 普通会话后端支持跨用户安装，Dhizuku / 非 ADB 后端不适用）
    private val _enableCustomInstallUser = MutableStateFlow(false)
    val enableCustomInstallUser: StateFlow<Boolean> = _enableCustomInstallUser.asStateFlow()

    private val _targetInstallUserId = MutableStateFlow(InstallUserOptions.currentUserId())
    val targetInstallUserId: StateFlow<Int> = _targetInstallUserId.asStateFlow()

    private val _targetInstallUserName = MutableStateFlow("")
    val targetInstallUserName: StateFlow<String> = _targetInstallUserName.asStateFlow()

    private val logManager = LogManager.getInstance()

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshPrivilegeStatus()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        refreshPrivilegeStatus()
    }

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == 123) {
            val msg = if (grantResult == PackageManager.PERMISSION_GRANTED) "Shizuku permission granted" else "Shizuku permission denied"
            logManager.addLog(msg)
            refreshPrivilegeStatus()
        }
    }

    init {
        loadSwitchStates()
        refreshPrivilegeStatus()

        try {
            Shizuku.addBinderReceivedListener(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        } catch (e: Exception) {
            logManager.addLog("Shizuku listener registration failed: ${e.message}")
        }
    }

    override fun onCleared() {
        super.onCleared()
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Exception) {}
    }

    fun refreshPrivilegeStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            val mode = PrivilegeHelper.getCurrentMode(context)
            val status = PrivilegeHelper.getStatus(context, mode)
            val useShizuku = PrivilegeHelper.isShizukuEnabled(context)
            val useDhizuku = PrivilegeHelper.isDhizukuEnabled(context)
            withContext(Dispatchers.Main) {
                _privilegeMode.value = mode
                _privilegeStatus.value = status
                _useShizuku.value = useShizuku
                _useDhizuku.value = useDhizuku
                updateInstallButtonState()
            }
        }
    }

    fun switchPrivilegeMode() {
        logManager.addLog("Privilege mode switch requested", "Install UI")
        viewModelScope.launch(Dispatchers.IO) {
            val newMode = PrivilegeHelper.switchMode(context)
            val status = PrivilegeHelper.getStatus(context, newMode)
            withContext(Dispatchers.Main) {
                _privilegeMode.value = newMode
                _privilegeStatus.value = status
                logManager.addLog("Switched to ${PrivilegeHelper.getModeName(newMode)}")
            }
        }
    }

    fun requestPrivilegePermission() {
        logManager.addLog(
            "Privilege action requested for ${PrivilegeHelper.getModeName(_privilegeMode.value)}",
            "Install UI"
        )
        viewModelScope.launch(Dispatchers.IO) {
            when (_privilegeStatus.value) {
                PrivilegeHelper.PrivilegeStatus.NOT_INSTALLED -> {
                    PrivilegeHelper.openGithubPage(context, _privilegeMode.value)
                    logManager.addLog("${PrivilegeHelper.getModeName(_privilegeMode.value)} not installed")
                }
                PrivilegeHelper.PrivilegeStatus.NOT_RUNNING -> {
                    PrivilegeHelper.openPrivilegeApp(context, _privilegeMode.value)
                    logManager.addLog("Opening ${PrivilegeHelper.getModeName(_privilegeMode.value)}")
                }
                PrivilegeHelper.PrivilegeStatus.NOT_AUTHORIZED,
                PrivilegeHelper.PrivilegeStatus.VERSION_TOO_LOW -> {
                    when (_privilegeMode.value) {
                        PrivilegeHelper.PrivilegeMode.SHIZUKU -> {
                            try {
                                if (Shizuku.pingBinder()) {
                                    logManager.addLog("Requesting Shizuku authorization", "Install UI")
                                    Shizuku.requestPermission(123)
                                } else {
                                    logManager.addLog("Shizuku authorization unavailable: service not running", "Install UI")
                                }
                            } catch (e: Exception) {
                                logManager.addLog("Shizuku error: ${e.message}")
                            }
                        }
                        PrivilegeHelper.PrivilegeMode.DHIZUKU -> {
                            logManager.addLog("Requesting Dhizuku authorization", "Install UI")
                            PrivilegeHelper.requestDhizukuPermission(context) { _ ->
                                viewModelScope.launch(Dispatchers.IO) {
                                    val status = PrivilegeHelper.getStatus(context, PrivilegeHelper.PrivilegeMode.DHIZUKU)
                                    withContext(Dispatchers.Main) {
                                        _privilegeStatus.value = status
                                        updateInstallButtonState()
                                    }
                                }
                            }
                        }
                    }
                }
                else -> {}
            }
        }
    }

    fun onFileSelected(uri: Uri?) {
        if (uri == null) {
            logManager.addLog("Installation file selection cancelled", "Install")
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                logManager.addLog("Preparing selected installation file: $uri", "Install")
                val fileName = getFileNameFromUri(uri)
                withContext(Dispatchers.Main) {
                    _selectedFileName.value = fileName
                    _installCompleted.value = false
                    // 大安装包物化耗时较长，先进入加载态：安装按钮禁用并显示加载动画
                    _isLoadingPackage.value = true
                    updateInstallButtonState()
                }

                val path = getFilePathFromUri(uri)
                if (path != null) {
                    val isXapk = XapkInstaller.isXapkFile(path)
                    // 既不是 APK 也不是含 APK 的容器（例如普通 ZIP）直接拒绝
                    if (!isXapk && !XapkInstaller.isApkFile(path)) {
                        logManager.addLog("Selected file is not an installable package: $path")
                        withContext(Dispatchers.Main) {
                            _selectedFilePath.value = null
                            _selectedFileName.value = null
                            _fileType.value = null
                            Toast.makeText(
                                context,
                                R.string.unsupported_file_type,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        return@launch
                    }
                    val type = XapkInstaller.getFileTypeDescription(context, path)

                    withContext(Dispatchers.Main) {
                        _selectedFilePath.value = path
                        _selectedFileName.value = fileName
                        _isXapkFile.value = isXapk
                        _fileType.value = type
                    }

                    logManager.addLog("File selected: $path")
                } else {
                    logManager.addLog("Selected installation file could not be prepared", "Install")
                }
            } catch (e: Exception) {
                logManager.addLog("Error selecting file: ${e.message}")
            } finally {
                withContext(Dispatchers.Main) {
                    _isLoadingPackage.value = false
                    updateInstallButtonState()
                }
            }
        }
    }

    private fun getFilePathFromUri(uri: Uri): String? {
        return try {
            if (uri.scheme == "file") {
                return uri.path
            }

            // 导入新包前先回收上一次的副本，否则缓存会随安装次数无限增长。
            InstallCacheCleaner.deleteStaleInstallFiles(context)
            val cacheFile = File(
                InstallCacheCleaner.installCacheDir(context),
                getFileNameFromUri(uri) ?: "file.apk"
            )
            // 先删除旧副本：复制失败时不能把上一次的同名缓存文件当成待安装包
            cacheFile.delete()
            logManager.addLog("Copying installation file to ${cacheFile.absolutePath}", "Install")

            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(cacheFile).use { output ->
                    input.copyTo(output)
                }
                true
            } ?: false

            if (!copied) {
                logManager.addLog("Error getting file path: cannot open $uri")
                return null
            }
            logManager.addLog("Installation file copied to ${cacheFile.absolutePath}", "Install")
            cacheFile.absolutePath
        } catch (e: Exception) {
            logManager.addLog("Error getting file path: ${e.message}")
            null
        }
    }

    private fun getFileNameFromUri(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0) cursor.getString(nameIndex) else null
                } else null
            } ?: uri.lastPathSegment
        } catch (_: Exception) {
            uri.lastPathSegment
        }
    }

    fun refreshFileInfo() {
        val path = _selectedFilePath.value ?: run {
            logManager.addLog("Refresh package information ignored: no package selected", "Install UI")
            return
        }

        logManager.addLog("Refreshing package information: $path", "Install UI")

        viewModelScope.launch(Dispatchers.IO) {
            val isXapk = XapkInstaller.isXapkFile(path)
            val type = XapkInstaller.getFileTypeDescription(context, path)

            withContext(Dispatchers.Main) {
                _isXapkFile.value = isXapk
                _fileType.value = type
            }

            logManager.addLog("File info refreshed")
        }
    }

    fun install() {
        logManager.addLog("Install button pressed", "Install UI")
        val path = _selectedFilePath.value ?: run {
            logManager.addLog("Installation not started: no package selected", "Install")
            return
        }

        val currentAuthorizer = if (_privilegeMode.value == PrivilegeHelper.PrivilegeMode.DHIZUKU) {
            Authorizer.Dhizuku
        } else {
            Authorizer.Shizuku
        }
        val installed = PackageInfoHelper.isApkInstalled(context, path)
        val ordered: List<Authorizer> =
            SmartAuthorizer.resolveInstallPlan(context, currentAuthorizer, installed)

        logManager.addLog(
            "Installation plan resolved: installed=$installed, methods=${ordered.joinToString { it.value }}",
            "Install"
        )

        if (ordered.isEmpty()) {
            logManager.addLog("No available authorizer for install")
            Toast.makeText(
                context,
                context.getString(R.string.no_available_authorizer),
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val isXapk = _isXapkFile.value
        _isInstalling.value = true
        _installProgress.value = 0

        viewModelScope.launch(Dispatchers.IO) {
            var lastError: String? = null

            for (authorizer in ordered) {
                logManager.addLog("Trying authorizer: ${context.getString(authorizer.displayNameRes)}")
                val result = runCatching { tryInstall(path, isXapk, authorizer) }

                if (result.isSuccess) {
                    val message = result.getOrNull()
                        ?: context.getString(R.string.install_success_simple)
                    logManager.addLog(message)
                    withContext(Dispatchers.Main) {
                        _isInstalling.value = false
                        _installCompleted.value = true
                        clearSelection("Installation completed; selected package cleared")
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    }
                    return@launch
                } else {
                    lastError = result.exceptionOrNull()?.message
                    logManager.addLog("Authorizer failed: $lastError")
                    _installProgress.value = 0
                }
            }

            withContext(Dispatchers.Main) {
                _isInstalling.value = false
                Toast.makeText(
                    context,
                    lastError ?: context.getString(R.string.install_failed, ""),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    /**
     * 使用单个授权方式安装，并用协程挂起等待其回调结果。
     * 失败时抛出异常，供回退循环捕获并尝试下一个授权方式。
     */
    private suspend fun tryInstall(path: String, isXapk: Boolean, authorizer: Authorizer): String =
        suspendCancellableCoroutine { cont ->
            InstallDispatcher.install(
                context = context,
                authorizer = authorizer,
                filePath = path,
                isXapk = isXapk,
                replaceExisting = prefs.getBoolean("replace_existing_app", true),
                grantPermissions = prefs.getBoolean("auto_grant_permissions", false),
                callback = object : InstallDispatcher.Callback {
                    override fun onProgress(message: String) {
                        logManager.addLog(message)
                    }

                    override fun onSuccess(message: String) {
                        if (cont.isActive) cont.resume(message)
                    }

                    override fun onError(error: String) {
                        if (cont.isActive) cont.resumeWith(Result.failure(Exception(error)))
                    }
                }
            )
        }

    fun requestFilePicker() {
        logManager.addLog("File picker opened", "Install UI")
    }

    fun requestStoragePermission() {
        logManager.addLog("Storage permission requested before opening file picker", "Install UI")
    }

    fun requestAllFilesAccess() {
        logManager.addLog("All-files access settings opened before file picker", "Install UI")
    }

    fun onInstallerRequesterPackageDialogOpened() {
        logManager.addLog("Installer/requester package selector opened", "Install UI")
    }

    fun onInstallerRequesterPackageDialogDismissed() {
        logManager.addLog("Installer/requester package selector dismissed", "Install UI")
    }

    fun onStoragePermissionResult(isGranted: Boolean) {
        logManager.addLog(
            "Storage permission ${if (isGranted) "granted; opening file picker" else "denied"}",
            "Install UI"
        )
    }

    fun onManageStorageResult(isGranted: Boolean) {
        logManager.addLog(
            "All-files access ${if (isGranted) "granted; opening file picker" else "not granted"}",
            "Install UI"
        )
    }

    fun clearSelection(reason: String = "Selected installation package cleared") {
        val selectedFile = _selectedFileName.value ?: _selectedFilePath.value
        logManager.addLog(
            if (selectedFile == null) "$reason (nothing was selected)" else "$reason: $selectedFile",
            "Install UI"
        )
        _selectedFilePath.value = null
        _selectedFileName.value = null
        _fileType.value = null
        _isXapkFile.value = false
        updateInstallButtonState()
    }

    private fun updateInstallButtonState() {
        val path = _selectedFilePath.value
        val fileSelected = !path.isNullOrEmpty()
        // 当前授权器对应的开关关闭时不使用特权授权器，无需等待 Shizuku/Dhizuku 授权
        val privilegeEnabled = when (_privilegeMode.value) {
            PrivilegeHelper.PrivilegeMode.SHIZUKU -> _useShizuku.value
            PrivilegeHelper.PrivilegeMode.DHIZUKU -> _useDhizuku.value
        }
        val privilegeReady = !privilegeEnabled ||
            _privilegeStatus.value == PrivilegeHelper.PrivilegeStatus.AUTHORIZED
        _isInstallEnabled.value = privilegeReady && fileSelected && !_isInstalling.value && !_isLoadingPackage.value
    }

    private fun loadSwitchStates() {
        _enableCustomPackageName.value = prefs.getBoolean("enable_custom_package_name", true)
        _allowTestPackages.value = prefs.getBoolean("allow_test_packages", false)
        // 加载安装器包名选择，首次启动默认 shell
        val savedPackage = prefs.getString("installer_package", "")?.ifEmpty { "com.android.shell" } ?: "com.android.shell"
        _selectedInstallerPackage.value = savedPackage

        // 加载请求者包名选择
        _enableCustomRequesterPackage.value = prefs.getBoolean("enable_custom_requester_package", false)
        // 首次启动默认请求者为当前应用
        val savedRequesterPackage = prefs.getString("requester_package", "")?.ifEmpty { "io.github.huidoudour.Installer" } ?: "io.github.huidoudour.Installer"
        _selectedRequesterPackage.value = savedRequesterPackage

        // 指定用户安装配置
        refreshCustomInstallUser()
    }

    fun saveSwitchStates() {
        prefs.edit()
            .putBoolean("enable_custom_package_name", _enableCustomPackageName.value)
            .putBoolean("allow_test_packages", _allowTestPackages.value)
            .putBoolean("enable_custom_requester_package", _enableCustomRequesterPackage.value)
            .apply()
    }

    fun setEnableCustomPackageName(value: Boolean) {
        // 关闭时固定授权器包名为 com.android.shell，由 install helper 处理
        _enableCustomPackageName.value = value
        saveSwitchStates()
        logManager.addLog("Custom installer package ${if (value) "enabled" else "disabled"}", "Install UI")
    }

    fun setSelectedInstallerPackage(packageName: String) {
        _selectedInstallerPackage.value = packageName
        saveSwitchStates()
        logManager.addLog("Installer package selected: $packageName", "Install UI")
    }

    fun setAllowTestPackages(value: Boolean) {
        _allowTestPackages.value = value
        saveSwitchStates()
        logManager.addLog("Allow test packages ${if (value) "enabled" else "disabled"}", "Install UI")
    }

    fun setEnableCustomRequesterPackage(value: Boolean) {
        _enableCustomRequesterPackage.value = value
        saveSwitchStates()
        logManager.addLog("Custom requester package ${if (value) "enabled" else "disabled"}", "Install UI")
    }

    fun setSelectedRequesterPackage(packageName: String) {
        _selectedRequesterPackage.value = packageName
        saveSwitchStates()
        logManager.addLog("Requester package selected: $packageName", "Install UI")
    }

    fun setEnableCustomInstallUser(value: Boolean) {
        _enableCustomInstallUser.value = value
        InstallUserOptions.setEnabled(context, value)
        logManager.addLog("Custom install user ${if (value) "enabled" else "disabled"}", "Install UI")
    }

    fun setTargetInstallUser(userId: Int, userName: String) {
        _targetInstallUserId.value = userId
        _targetInstallUserName.value = userName
        InstallUserOptions.setTargetUser(context, userId, userName)
        logManager.addLog("Target install user selected: $userName (id=$userId)", "Install UI")
    }

    /** 重新读取「指定用户安装」全局配置（独立安装对话框可能修改了同一份配置） */
    fun refreshCustomInstallUser() {
        _enableCustomInstallUser.value = InstallUserOptions.isEnabled(context)
        _targetInstallUserId.value = InstallUserOptions.getTargetUserId(context)
        _targetInstallUserName.value = InstallUserOptions.getTargetUserName(context)
    }
}
