package dev.huidoudour.installer.ui.installer

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.huidoudour.installer.auth.InstallUserOptions
import dev.huidoudour.installer.auth.PrivilegeHelper
import dev.huidoudour.installer.ui.dialogs.InstallerRequesterPackageDialog
import dev.huidoudour.installer.ui.dialogs.InstallUserDialog
import dev.huidoudour.installer.ui.theme.SmallShape
import dev.huidoudour.installer.util.FilePickerHelper
import dev.huidoudour.installer.R

// Brand colors matching source project button tints
private val ButtonPrimaryBlue = Color(0xFF2196F3)
private val ButtonSecondaryGreen = Color(0xFF4CAF50)

/**
 * InstallerScreen - 主安装界面
 * 包含三张卡片：权限状态、文件选择、安装选项
 */
@Composable
fun InstallerScreen(
    viewModel: InstallerViewModel = viewModel()
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()
    var showPackageDialog by remember { mutableStateOf(false) }
    var showInstallUserDialog by remember { mutableStateOf(false) }

    val privilegeStatus: PrivilegeHelper.PrivilegeStatus by viewModel.privilegeStatus.collectAsState()
    val privilegeMode by viewModel.privilegeMode.collectAsState()
    val useShizuku by viewModel.useShizuku.collectAsState()
    val useDhizuku by viewModel.useDhizuku.collectAsState()
    val selectedFileName by viewModel.selectedFileName.collectAsState()
    val fileType by viewModel.fileType.collectAsState()
    val isInstallEnabled by viewModel.isInstallEnabled.collectAsState()
    val isInstalling by viewModel.isInstalling.collectAsState()
    val installCompleted by viewModel.installCompleted.collectAsState()
    // 正在物化所选安装包（大包耗时较长，期间安装按钮切换为加载动画）
    val isLoadingPackage by viewModel.isLoadingPackage.collectAsState()
    val enableCustomPackageName by viewModel.enableCustomPackageName.collectAsState()
    val allowTestPackages by viewModel.allowTestPackages.collectAsState()
    val enableCustomRequesterPackage by viewModel.enableCustomRequesterPackage.collectAsState()
    val enableCustomInstallUser by viewModel.enableCustomInstallUser.collectAsState()
    val targetInstallUserId by viewModel.targetInstallUserId.collectAsState()
    val targetInstallUserName by viewModel.targetInstallUserName.collectAsState()

    // 目标用户展示文本：所有用户 / 已知名称显示「名称 (ID: x)」/ 未知回退「用户 x」
    val targetInstallUserLabel = when {
        InstallUserOptions.isAllUsers(targetInstallUserId) ->
            stringResource(R.string.install_user_all_users)
        targetInstallUserName.isBlank() ->
            stringResource(R.string.install_user_default_name, targetInstallUserId)
        else ->
            stringResource(R.string.install_user_entry_format, targetInstallUserName, targetInstallUserId)
    }

    // 从后台返回时自动刷新权限状态（处理 Dhizuku 手动授权/撤权场景）
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPrivilegeStatus()
                // 独立安装对话框可能修改了「指定用户安装」全局配置，返回时同步
                viewModel.refreshCustomInstallUser()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        viewModel.onFileSelected(uri)
    }

    val storagePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        viewModel.onStoragePermissionResult(isGranted)
        if (isGranted) {
            viewModel.requestFilePicker()
            filePickerLauncher.launch(FilePickerHelper.createFilePickerIntent(context))
        }
    }

    val manageStorageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        val isGranted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()
        viewModel.onManageStorageResult(isGranted)
        if (isGranted) {
            viewModel.requestFilePicker()
            filePickerLauncher.launch(FilePickerHelper.createFilePickerIntent(context))
        }
    }

    // MD3 背景包裹，恢复原有样式
    Surface(
        modifier = Modifier
            .fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(16.dp)
        ) {
            // Card 1: Privilege Status（始终显示；当前授权器对应的开关关闭时状态显示为已关闭）
            val privilegeEnabled = when (privilegeMode) {
                PrivilegeHelper.PrivilegeMode.SHIZUKU -> useShizuku
                PrivilegeHelper.PrivilegeMode.DHIZUKU -> useDhizuku
            }
            PrivilegeStatusCard(
                privilegeMode = privilegeMode,
                status = privilegeStatus,
                onSwitchPrivilege = { viewModel.switchPrivilegeMode() },
                onRequestPermission = { viewModel.requestPrivilegePermission() },
                enabled = privilegeEnabled
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Card 2: File Selection
            FileSelectionCard(
                selectedFileName = selectedFileName,
                fileType = fileType,
                onSelectFile = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        if (Environment.isExternalStorageManager()) {
                            viewModel.requestFilePicker()
                            filePickerLauncher.launch(FilePickerHelper.createFilePickerIntent(context))
                        } else {
                            viewModel.requestAllFilesAccess()
                            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                            intent.data = Uri.parse("package:${context.packageName}")
                            manageStorageLauncher.launch(intent)
                        }
                    } else {
                        viewModel.requestStoragePermission()
                        storagePermissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                    }
                },
                onRefreshFileInfo = { viewModel.refreshFileInfo() },
                // 长按选择安装包按钮：清除当前已选中的安装包
                onClearFile = {
                    viewModel.clearSelection("Selected installation package cleared by long press")
                    Toast.makeText(
                        context,
                        context.getString(R.string.clear_selected_package),
                        Toast.LENGTH_SHORT
                    ).show()
                },
                onInstall = { viewModel.install() },
                isInstallEnabled = isInstallEnabled,
                isInstalling = isInstalling,
                installCompleted = installCompleted,
                isLoadingPackage = isLoadingPackage
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Card 3: Install Options
            InstallOptionsCard(
                enableCustomPackageName = enableCustomPackageName,
                onEnableCustomPackageNameChange = { enabled ->
                    viewModel.setEnableCustomPackageName(enabled)
                    val pkg = if (enabled) {
                        context.getSharedPreferences("app_settings", android.content.Context.MODE_PRIVATE)
                            .getString("installer_package", "")
                            ?.ifEmpty { "com.android.shell" }
                            ?: "com.android.shell"
                    } else {
                        "com.android.shell"
                    }
                    Toast.makeText(
                        context,
                        context.getString(R.string.custom_package_name_setting_changed, pkg),
                        Toast.LENGTH_SHORT
                    ).show()
                },
                allowTestPackages = allowTestPackages,
                onAllowTestPackagesChange = { enabled ->
                    viewModel.setAllowTestPackages(enabled)
                    Toast.makeText(
                        context,
                        context.getString(
                            R.string.allow_test_packages_setting_changed,
                            context.getString(if (enabled) R.string.enabled else R.string.disabled)
                        ),
                        Toast.LENGTH_SHORT
                    ).show()
                },
                // Dhizuku 走 PackageInstaller.Session AIDL，不支持 -t 参数
                isTestPackagesOptionEnabled = privilegeMode != PrivilegeHelper.PrivilegeMode.DHIZUKU,
                onSwitchPackage = {
                    viewModel.onInstallerRequesterPackageDialogOpened()
                    showPackageDialog = true
                },
                // 请求者参数
                enableCustomRequesterPackage = enableCustomRequesterPackage,
                onEnableCustomRequesterPackageChange = { enabled ->
                    viewModel.setEnableCustomRequesterPackage(enabled)
                    Toast.makeText(
                        context,
                        context.getString(
                            R.string.custom_requester_package_setting_changed,
                            context.getString(if (enabled) R.string.enabled else R.string.disabled)
                        ),
                        Toast.LENGTH_SHORT
                    ).show()
                },
                // 指定用户安装：仅 Shizuku 普通会话后端支持跨用户安装
                enableCustomInstallUser = enableCustomInstallUser,
                onEnableCustomInstallUserChange = { enabled ->
                    viewModel.setEnableCustomInstallUser(enabled)
                    Toast.makeText(
                        context,
                        context.getString(
                            R.string.custom_install_user_setting_changed,
                            context.getString(if (enabled) R.string.enabled else R.string.disabled)
                        ),
                        Toast.LENGTH_SHORT
                    ).show()
                },
                isCustomInstallUserOptionEnabled = privilegeMode != PrivilegeHelper.PrivilegeMode.DHIZUKU,
                targetInstallUserLabel = targetInstallUserLabel,
                onSelectTargetInstallUser = { showInstallUserDialog = true }
            )

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    if (showPackageDialog) {
        InstallerRequesterPackageDialog(
            context = context,
            onDismiss = {
                viewModel.onInstallerRequesterPackageDialogDismissed()
                showPackageDialog = false
            },
            onInstallerConfirmed = {
                viewModel.setSelectedInstallerPackage(it)
                showPackageDialog = false
                Toast.makeText(
                    context,
                    context.getString(R.string.installer_package_changed),
                    Toast.LENGTH_SHORT
                ).show()
            },
            onRequesterConfirmed = { viewModel.setSelectedRequesterPackage(it) }
        )
    }

    if (showInstallUserDialog) {
        InstallUserDialog(
            context = context,
            selectedUserId = targetInstallUserId,
            onDismiss = { showInstallUserDialog = false },
            onConfirmed = { userId, userName ->
                viewModel.setTargetInstallUser(userId, userName)
                showInstallUserDialog = false
                val label = when {
                    InstallUserOptions.isAllUsers(userId) ->
                        context.getString(R.string.install_user_all_users)
                    userName.isBlank() ->
                        context.getString(R.string.install_user_default_name, userId)
                    else ->
                        context.getString(R.string.install_user_entry_format, userName, userId)
                }
                Toast.makeText(
                    context,
                    context.getString(R.string.target_install_user_changed, label),
                    Toast.LENGTH_SHORT
                ).show()
            }
        )
    }

}

@Composable
fun PrivilegeStatusCard(
    privilegeMode: PrivilegeHelper.PrivilegeMode,
    status: PrivilegeHelper.PrivilegeStatus,
    onSwitchPrivilege: () -> Unit,
    onRequestPermission: () -> Unit,
    enabled: Boolean = true
) {
    val context = LocalContext.current

    val statusColor = when (status) {
        PrivilegeHelper.PrivilegeStatus.AUTHORIZED -> Color(0xFF388E3C)      // success green
        PrivilegeHelper.PrivilegeStatus.NOT_AUTHORIZED -> Color(0xFFFF9800)   // warning orange
        else -> Color(0xFFD32F2F)                                             // error red
    }

    val statusBackgroundColor by animateColorAsState(
        targetValue = statusColor.copy(alpha = 0.12f),
        label = "statusBg"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
    ) {
        // Title row: "%s Status" / "%s Status" + Switch button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.privilege_status_title, PrivilegeHelper.getModeName(privilegeMode)),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold
                )
            )

            // Switch button - TonalButton style matching original
            Surface(
                shape = SmallShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                onClick = onSwitchPrivilege
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.switch_privilege),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Status indicator row - colored dot + status text
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = SmallShape,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            color = statusBackgroundColor
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(statusColor)
                )

                Spacer(modifier = Modifier.width(12.dp))

                Text(
                    text = if (!enabled) {
                        context.getString(R.string.disabled)
                    } else when (status) {
                        PrivilegeHelper.PrivilegeStatus.NOT_INSTALLED -> context.getString(R.string.privilege_not_installed_status, PrivilegeHelper.getModeName(privilegeMode))
                        PrivilegeHelper.PrivilegeStatus.NOT_RUNNING -> context.getString(R.string.privilege_not_running_status, PrivilegeHelper.getModeName(privilegeMode))
                        PrivilegeHelper.PrivilegeStatus.NOT_AUTHORIZED -> context.getString(R.string.privilege_not_authorized_status)
                        PrivilegeHelper.PrivilegeStatus.AUTHORIZED -> context.getString(R.string.privilege_authorized_status)
                        PrivilegeHelper.PrivilegeStatus.VERSION_TOO_LOW -> context.getString(R.string.privilege_version_low_status)
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Grant/Download/Open/Authorized button - matching source project button_secondary (green)
        // 当前授权模式的开关关闭时一并禁用（灰化），不再触发跳转授权器的操作
        Button(
            onClick = onRequestPermission,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(12.dp),
            enabled = enabled && status != PrivilegeHelper.PrivilegeStatus.AUTHORIZED,
            colors = ButtonDefaults.buttonColors(
                containerColor = ButtonSecondaryGreen,
                contentColor = Color.White,
                disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
            ),
            contentPadding = PaddingValues(16.dp)
        ) {
            Text(
                text = when (status) {
                    PrivilegeHelper.PrivilegeStatus.NOT_INSTALLED -> context.getString(R.string.privilege_download_button, PrivilegeHelper.getModeName(privilegeMode))
                    PrivilegeHelper.PrivilegeStatus.NOT_RUNNING -> context.getString(R.string.privilege_open_button, PrivilegeHelper.getModeName(privilegeMode))
                    PrivilegeHelper.PrivilegeStatus.NOT_AUTHORIZED -> context.getString(R.string.privilege_request_auth_button)
                    PrivilegeHelper.PrivilegeStatus.AUTHORIZED -> context.getString(R.string.privilege_authorized_button)
                    PrivilegeHelper.PrivilegeStatus.VERSION_TOO_LOW -> context.getString(R.string.privilege_update_button, PrivilegeHelper.getModeName(privilegeMode))
                },
                fontSize = 14.sp
            )
        }
    }
}

@Composable
fun FileSelectionCard(
    selectedFileName: String?,
    fileType: String?,
    onSelectFile: () -> Unit,
    onClearFile: () -> Unit,
    onRefreshFileInfo: () -> Unit,
    onInstall: () -> Unit,
    isInstallEnabled: Boolean,
    isInstalling: Boolean,
    installCompleted: Boolean = false,
    isLoadingPackage: Boolean = false
) {
    val hasFile = selectedFileName != null

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
    ) {
        // Title row with refresh button (matching original btnRefreshFile)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.select_package),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.SemiBold
                    )
                )

                // Refresh button - TonalButton style matching original
                Surface(
                    shape = SmallShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    onClick = onRefreshFileInfo,
                    enabled = hasFile
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.refresh),
                            fontSize = 12.sp,
                            color = if (hasFile) MaterialTheme.colorScheme.onSecondaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

        // File info container
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                // 最小高度 56dp 保证未选/已选文件时高度稳定；文件名或类型标签换行时按内容增高，避免二级文本被裁切。
                .heightIn(min = 56.dp),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            color = if (hasFile) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // 纵向内缩 8dp：两行文本（文件名 + 类型标签）共约 40dp，可完整容纳在 56dp 内。
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (hasFile) Icons.Default.Star else Icons.Default.Add,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = if (hasFile) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = selectedFileName ?: stringResource(R.string.no_file_selected),
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                        color = if (hasFile) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (fileType != null && hasFile) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = fileType,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            ),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Select file button - matching source project button_primary (blue)
        // 已选中安装包时长按按钮可清除当前选择（Button 不支持长按，故改用 combinedClickable）
        val selectButtonEnabled = !isLoadingPackage
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .clip(RoundedCornerShape(12.dp))
                .combinedClickable(
                    enabled = selectButtonEnabled,
                    onLongClick = if (hasFile) onClearFile else null,
                    onClick = onSelectFile
                ),
            shape = RoundedCornerShape(12.dp),
            color = if (selectButtonEnabled) ButtonPrimaryBlue
            else ButtonPrimaryBlue.copy(alpha = 0.5f),
            contentColor = Color.White
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.select_package_file),
                    fontSize = 14.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 加载安装包 / 安装进行中都属于忙碌态：按钮不可点击并展示加载动画
        val isBusy = isLoadingPackage || isInstalling
        // Install button - green when ready, blue after complete
        val installButtonColor = when {
            installCompleted -> ButtonPrimaryBlue
            isInstallEnabled || isBusy -> ButtonSecondaryGreen
            else -> MaterialTheme.colorScheme.surfaceVariant
        }
        Button(
            onClick = onInstall,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            enabled = isInstallEnabled && !isBusy,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = installButtonColor,
                contentColor = Color.White,
                // 忙碌态保留主题色（半透明），避免禁用底色上指示器与文字看不清
                disabledContainerColor = when {
                    installCompleted -> ButtonPrimaryBlue.copy(alpha = 0.5f)
                    isBusy -> ButtonSecondaryGreen.copy(alpha = 0.6f)
                    else -> MaterialTheme.colorScheme.surfaceVariant
                },
                disabledContentColor = when {
                    installCompleted -> Color.White.copy(alpha = 0.7f)
                    isBusy -> Color.White
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            ),
            contentPadding = PaddingValues(16.dp)
        ) {
            if (isBusy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = Color.White,
                    strokeWidth = 2.dp
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = when {
                    isLoadingPackage -> stringResource(R.string.preparing)
                    isInstalling -> stringResource(R.string.installing_progress)
                    else -> stringResource(R.string.install_apk)
                },
                fontSize = 15.sp
            )
        }
    }
}

@Composable
fun InstallOptionsCard(
    enableCustomPackageName: Boolean,
    onEnableCustomPackageNameChange: (Boolean) -> Unit,
    allowTestPackages: Boolean,
    onAllowTestPackagesChange: (Boolean) -> Unit,
    isTestPackagesOptionEnabled: Boolean,
    onSwitchPackage: () -> Unit,
    enableCustomRequesterPackage: Boolean = false,
    onEnableCustomRequesterPackageChange: (Boolean) -> Unit = {},
    enableCustomInstallUser: Boolean = false,
    onEnableCustomInstallUserChange: (Boolean) -> Unit = {},
    isCustomInstallUserOptionEnabled: Boolean = true,
    targetInstallUserLabel: String = "",
    onSelectTargetInstallUser: () -> Unit = {}
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.install_options),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold
                )
            )
            Surface(
                shape = SmallShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                onClick = onSwitchPackage
            ) {
                Text(
                    text = stringResource(R.string.switch_installer_package),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Single card with all option rows
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column {
                SwitchRow(
                    title = stringResource(R.string.enable_custom_package_name),
                    checked = enableCustomPackageName,
                    onCheckedChange = onEnableCustomPackageNameChange
                )
                HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outline)
                SwitchRow(
                    title = stringResource(R.string.enable_custom_requester_package),
                    checked = enableCustomRequesterPackage,
                    onCheckedChange = onEnableCustomRequesterPackageChange
                )
                HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outline)
                // 允许安装测试包 (-t)
                SwitchRow(
                    title = stringResource(R.string.allow_test_packages),
                    checked = allowTestPackages && isTestPackagesOptionEnabled,
                    onCheckedChange = onAllowTestPackagesChange,
                    enabled = isTestPackagesOptionEnabled
                )
                HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outline)
                // 指定用户安装（仅 Shizuku shell 会话后端支持，Dhizuku 禁用）
                SwitchRow(
                    title = stringResource(R.string.enable_custom_install_user),
                    checked = enableCustomInstallUser && isCustomInstallUserOptionEnabled,
                    onCheckedChange = onEnableCustomInstallUserChange,
                    enabled = isCustomInstallUserOptionEnabled
                )
                if (enableCustomInstallUser && isCustomInstallUserOptionEnabled) {
                    HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outline)
                    TargetUserRow(
                        title = stringResource(R.string.target_install_user),
                        value = targetInstallUserLabel,
                        onClick = onSelectTargetInstallUser
                    )
                }
            }
        }
    }
}

/**
 * SwitchRow - 单个开关行，用于 InstallOptionsCard 的分段容器内
 */
@Composable
private fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val backgroundColor by animateColorAsState(
        targetValue = if (!enabled) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
        } else if (isPressed) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        label = "switchRowBg"
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp),
        shape = RoundedCornerShape(0.dp),
        color = backgroundColor,
        onClick = { if (enabled) onCheckedChange(!checked) }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
                checked = checked,
                onCheckedChange = { if (enabled) onCheckedChange(it) },
                enabled = enabled
            )
        }
    }
}

/**
 * TargetUserRow - 目标用户选择行：右侧展示当前目标用户，点击打开用户选择对话框
 */
@Composable
private fun TargetUserRow(
    title: String,
    value: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp),
        shape = RoundedCornerShape(0.dp),
        color = MaterialTheme.colorScheme.surface,
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

