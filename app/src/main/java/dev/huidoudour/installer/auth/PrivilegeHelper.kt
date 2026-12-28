package dev.huidoudour.installer.auth

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import com.rosan.dhizuku.api.Dhizuku
import com.rosan.dhizuku.api.DhizukuRequestPermissionListener
import dev.huidoudour.installer.R
import rikka.shizuku.Shizuku

/**
 * 统一的权限管理工具类
 * 支持 Shizuku / Dhizuku 授权方式
 */
object PrivilegeHelper {

    private const val TAG = "PrivilegeHelper"

    private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    private const val SHIZUKU_GITHUB_URL = "https://github.com/RikkaApps/Shizuku"

    const val DHIZUKU_PACKAGE = "com.rosan.dhizuku"
    const val DHIZUKU_PACKAGE_CLONE = "me.huidoudour.dhizuku"
    private const val DHIZUKU_GITHUB_URL = "https://github.com/iamr0s/Dhizuku"

    private const val PREFS_NAME = "privilege_settings"
    private const val KEY_CURRENT_MODE = "current_mode"
    private const val KEY_USE_SHIZUKU = "use_shizuku"
    private const val KEY_USE_DHIZUKU = "use_dhizuku"
    private const val KEY_USE_SHIZUKU_TERMINAL = "use_shizuku_terminal"
    private const val KEY_USE_SHIZUKU_NON_ADB = "use_shizuku_non_adb"

    // 旧版单一开关，仅用于迁移：新键缺失时以其取值作为默认值
    private const val KEY_LEGACY_USE_PRIVILEGED = "use_privileged_install"

    enum class PrivilegeMode {
        SHIZUKU,
        DHIZUKU
    }

    enum class PrivilegeStatus {
        NOT_INSTALLED,      // 授权器未安装
        NOT_RUNNING,        // 授权器未运行
        NOT_AUTHORIZED,     // 未授权
        AUTHORIZED,         // 已授权
        VERSION_TOO_LOW    // 版本过低
    }

    /**
     * 获取当前实际活跃的 Dhizuku 授权器包名
     * 优先通过 DevicePolicyManager 检测被设为 DeviceOwner / ProfileOwner 的版本
     * DPM 检测不到时，优先返回克隆版（用户主动安装的版本）
     */
    fun getActiveDhizukuPackage(context: Context): String? {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        if (dpm != null) {
            // 区分设备所有者与资料所有者（Profile Owner）：
            // 日志中不再笼统地写成 device/profile owner，便于定位安装策略差异
            if (dpm.isDeviceOwnerApp(DHIZUKU_PACKAGE)) {
                Log.d(TAG, "DPM: original is device owner")
                return DHIZUKU_PACKAGE
            }
            if (dpm.isProfileOwnerApp(DHIZUKU_PACKAGE)) {
                Log.d(TAG, "DPM: original is profile owner")
                return DHIZUKU_PACKAGE
            }
            if (dpm.isDeviceOwnerApp(DHIZUKU_PACKAGE_CLONE)) {
                Log.d(TAG, "DPM: clone is device owner")
                return DHIZUKU_PACKAGE_CLONE
            }
            if (dpm.isProfileOwnerApp(DHIZUKU_PACKAGE_CLONE)) {
                Log.d(TAG, "DPM: clone is profile owner")
                return DHIZUKU_PACKAGE_CLONE
            }
            Log.d(TAG, "DPM: neither package detected as device/profile owner")
        }
        // DPM 不可用或无检测结果时：克隆版优先（用户自己构建并安装的版本）
        // 注意：原版仅在 DPM 明确检测到时才优先返回
        val cloneInstalled = isPackageInstalled(context, DHIZUKU_PACKAGE_CLONE)
        val originalInstalled = isPackageInstalled(context, DHIZUKU_PACKAGE)
        Log.d(TAG, "Fallback detection: cloneInstalled=$cloneInstalled, originalInstalled=$originalInstalled")
        return when {
            cloneInstalled -> DHIZUKU_PACKAGE_CLONE
            originalInstalled -> DHIZUKU_PACKAGE
            else -> null
        }
    }

    /**
     * 获取已安装的 Dhizuku 包名（检测两个变体）
     * 仅根据「是否安装」判断，不关心谁被激活
     * @return 返回当前设备上已安装的 Dhizuku 包名，均未安装则返回 null
     */
    fun getInstalledDhizukuPackage(context: Context): String? {
        return when {
            isPackageInstalled(context, DHIZUKU_PACKAGE) -> DHIZUKU_PACKAGE
            isPackageInstalled(context, DHIZUKU_PACKAGE_CLONE) -> DHIZUKU_PACKAGE_CLONE
            else -> null
        }
    }

    /**
     * 检查指定包名是否已安装
     */
    private fun isPackageInstalled(context: Context, packageName: String): Boolean {
        return try {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    /**
     * 检查指定授权器是否已安装
     */
    fun isInstalled(context: Context, mode: PrivilegeMode): Boolean {
        return when (mode) {
            PrivilegeMode.SHIZUKU -> isPackageInstalled(context, SHIZUKU_PACKAGE)
            PrivilegeMode.DHIZUKU -> getInstalledDhizukuPackage(context) != null
        }
    }



    /**
     * 检查 Shizuku 状态
     *
     * Shizuku 开关关闭时直接返回，不进行任何 Shizuku 交互。
     */
    fun checkShizukuStatus(context: Context): PrivilegeStatus {
        if (!isShizukuEnabled(context)) {
            return PrivilegeStatus.NOT_RUNNING
        }
        return try {
            if (!Shizuku.pingBinder()) {
                return PrivilegeStatus.NOT_RUNNING
            }

            if (Shizuku.isPreV11() || Shizuku.getVersion() < 11) {
                return PrivilegeStatus.VERSION_TOO_LOW
            }

            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                PrivilegeStatus.AUTHORIZED
            } else {
                PrivilegeStatus.NOT_AUTHORIZED
            }
        } catch (_: Exception) {
            PrivilegeStatus.NOT_RUNNING
        }
    }

    /**
     * 检查 Dhizuku 状态
     * 支持原版 (com.rosan.dhizuku) 和重构版 (me.huidoudour.dhizuku)
     *
     * 流程：
     * 1. 通过 DevicePolicyManager 检测哪个包被设为设备/配置文件所有者（活跃的才有特权）
     * 2. 若 DPM 检测不到，尝试 Dhizuku.init() API 连接
     * 3. 最终回退到标准 Android 权限检测（signature 级别自动匹配）
     */
    fun checkDhizukuStatus(context: Context): PrivilegeStatus {
        // Dhizuku 开关关闭时直接返回，不进行任何 Dhizuku 交互
        if (!isDhizukuEnabled(context)) {
            return PrivilegeStatus.NOT_RUNNING
        }
        val activePkg = getActiveDhizukuPackage(context) ?: return PrivilegeStatus.NOT_INSTALLED

        return try {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            val isActive = dpm?.isDeviceOwnerApp(activePkg) == true || dpm?.isProfileOwnerApp(activePkg) == true

            if (!isActive) {
                // 安装了但未激活为设备/配置文件所有者，尝试 API 连接看能否用
                if (Dhizuku.init(context.applicationContext)) {
                    // API 连上了（非活跃但服务在运行？），继续检查权限
                    if (Dhizuku.isPermissionGranted()) {
                        return PrivilegeStatus.AUTHORIZED
                    }
                    try {
                        val process = Dhizuku.newProcess(arrayOf("echo", "test"), null, null)
                        process.destroy()
                        return PrivilegeStatus.AUTHORIZED
                    } catch (_: Exception) {
                        return PrivilegeStatus.NOT_AUTHORIZED
                    }
                }
                // API 连不上且未激活 → 未运行
                return PrivilegeStatus.NOT_RUNNING
            }

            // ---- 以下是已激活的情况 ----

            // 优先使用 Dhizuku API 检查
            if (Dhizuku.init(context.applicationContext)) {
                if (Dhizuku.isPermissionGranted()) {
                    return PrivilegeStatus.AUTHORIZED
                }
                try {
                    val process = Dhizuku.newProcess(arrayOf("echo", "test"), null, null)
                    process.destroy()
                    return PrivilegeStatus.AUTHORIZED
                } catch (_: Exception) {
                    return PrivilegeStatus.NOT_AUTHORIZED
                }
            }

            // API 连接失败（可能是克隆版），回退到权限检测
            val hasPermission = try {
                context.checkSelfPermission("com.rosan.dhizuku.permission.API") == PackageManager.PERMISSION_GRANTED
            } catch (_: Exception) {
                false
            }

            if (hasPermission) {
                PrivilegeStatus.AUTHORIZED
            } else {
                PrivilegeStatus.NOT_AUTHORIZED
            }
        } catch (e: Exception) {
            Log.e(TAG, "checkDhizukuStatus error: ${e.message}")
            PrivilegeStatus.NOT_RUNNING
        }
    }

    /**
     * 获取指定授权器的状态
     */
    fun getStatus(context: Context, mode: PrivilegeMode): PrivilegeStatus {
        // 该授权方式被全局开关禁用：跳过探测（不查询包名、不与 Shizuku/Dhizuku 交互）
        if (!isModeEnabled(context, mode)) {
            return PrivilegeStatus.NOT_RUNNING
        }

        if (!isInstalled(context, mode)) {
            return PrivilegeStatus.NOT_INSTALLED
        }

        return when (mode) {
            PrivilegeMode.SHIZUKU -> checkShizukuStatus(context)
            PrivilegeMode.DHIZUKU -> checkDhizukuStatus(context)
        }
    }

    /**
     * 请求 Shizuku 授权
     */
    fun requestShizukuPermission(requestCode: Int) {
        try {
            if (Shizuku.pingBinder() &&
                !(Shizuku.isPreV11() || Shizuku.getVersion() < 11) &&
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
            ) {
                Shizuku.requestPermission(requestCode)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * 请求 Dhizuku 授权
     * 支持原版 (com.rosan.dhizuku) 和重构版 (me.huidoudour.dhizuku)
     * 优先使用 API（namespace 未变时克隆版也可用），失败则引导手动授权
     * @param onResult 可选回调，授权完成后调用，参数为是否授权成功
     */
    fun requestDhizukuPermission(context: Context, onResult: ((Boolean) -> Unit)? = null) {
        val dhizukuPackage = getInstalledDhizukuPackage(context)
        if (dhizukuPackage == null) {
            Log.e(TAG, "No Dhizuku app installed")
            onResult?.invoke(false)
            return
        }

        // 统一尝试 API 连接（原版/克隆版均可）
        try {
            if (!Dhizuku.init(context.applicationContext)) {
                // API 连接失败
                Log.w(TAG, "Dhizuku API init failed, package=$dhizukuPackage")
                if (dhizukuPackage == DHIZUKU_PACKAGE_CLONE) {
                    // 克隆版：引导手动授权
                    openPrivilegeApp(context, PrivilegeMode.DHIZUKU)
                }
                onResult?.invoke(false)
                return
            }

            if (Dhizuku.isPermissionGranted()) {
                Log.d(TAG, "Dhizuku permission already granted")
                onResult?.invoke(true)
                return
            }

            Dhizuku.requestPermission(object : DhizukuRequestPermissionListener() {
                override fun onRequestPermission(grantResult: Int) {
                    val granted = grantResult == PackageManager.PERMISSION_GRANTED
                    if (granted) {
                        Log.d(TAG, "Dhizuku permission granted")
                    } else {
                        Log.w(TAG, "Dhizuku permission denied")
                    }
                    onResult?.invoke(granted)
                }
            })
        } catch (e: Exception) {
            Log.e(TAG, "Error requesting Dhizuku permission: ${e.message}")
            e.printStackTrace()
            if (dhizukuPackage == DHIZUKU_PACKAGE_CLONE) {
                // 克隆版 API 异常时引导手动授权
                openPrivilegeApp(context, PrivilegeMode.DHIZUKU)
            }
            onResult?.invoke(false)
        }
    }

    /**
     * 打开指定授权器应用
     */
    fun openPrivilegeApp(context: Context, mode: PrivilegeMode) {
        val packageName = when (mode) {
            PrivilegeMode.SHIZUKU -> SHIZUKU_PACKAGE
            PrivilegeMode.DHIZUKU -> getActiveDhizukuPackage(context) ?: run {
                Log.e(TAG, "No Dhizuku installed, cannot open")
                return
            }
        }
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
        intent?.let {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(it)
        }
    }

    /**
     * 打开 GitHub 项目页面
     */
    fun openGithubPage(context: Context, mode: PrivilegeMode) {
        val url = when (mode) {
            PrivilegeMode.SHIZUKU -> SHIZUKU_GITHUB_URL
            PrivilegeMode.DHIZUKU -> DHIZUKU_GITHUB_URL
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /**
     * 获取状态描述文本
     */
    fun getStatusDescription(status: PrivilegeStatus, context: Context): String {
        return when (status) {
            PrivilegeStatus.NOT_INSTALLED -> context.getString(R.string.privilege_status_not_installed)
            PrivilegeStatus.NOT_RUNNING -> context.getString(R.string.privilege_status_not_running)
            PrivilegeStatus.NOT_AUTHORIZED -> context.getString(R.string.privilege_status_not_authorized)
            PrivilegeStatus.AUTHORIZED -> context.getString(R.string.privilege_status_authorized)
            PrivilegeStatus.VERSION_TOO_LOW -> context.getString(R.string.privilege_status_version_too_low)
        }
    }

    /**
     * 获取授权器名称
     */
    fun getModeName(mode: PrivilegeMode): String {
        return when (mode) {
            PrivilegeMode.SHIZUKU -> "Shizuku"
            PrivilegeMode.DHIZUKU -> "Dhizuku"
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * 保存当前选择的授权器模式
     */
    fun saveCurrentMode(context: Context, mode: PrivilegeMode) {
        prefs(context).edit().putString(KEY_CURRENT_MODE, mode.name).apply()
    }

    /**
     * 获取当前选择的授权器模式
     */
    fun getCurrentMode(context: Context): PrivilegeMode {
        val modeName = prefs(context).getString(KEY_CURRENT_MODE, PrivilegeMode.SHIZUKU.name)
        return try {
            PrivilegeMode.valueOf(modeName ?: PrivilegeMode.SHIZUKU.name)
        } catch (_: IllegalArgumentException) {
            PrivilegeMode.SHIZUKU
        }
    }

    /**
     * 是否允许在安装时使用 Shizuku 特权授权器。
     * 关闭后安装不使用 Shizuku，便于在无该授权环境下测试。
     */
    fun isShizukuEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_USE_SHIZUKU, legacyPrivilegedDefault(context))

    fun setShizukuEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_USE_SHIZUKU, enabled).apply()
    }

    /**
     * 是否允许在安装时使用 Dhizuku 特权授权器。
     * 关闭后安装不使用 Dhizuku，便于在无该授权环境下测试。
     */
    fun isDhizukuEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_USE_DHIZUKU, legacyPrivilegedDefault(context))

    fun setDhizukuEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_USE_DHIZUKU, enabled).apply()
    }

    /**
     * 终端是否使用 Shizuku 会话（shell UID）。
     * 关闭后终端回退到 app UID 的 PTY 会话，便于在无 Shizuku 环境下测试。
     */
    fun isTerminalShizukuEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_USE_SHIZUKU_TERMINAL, true)

    fun setTerminalShizukuEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_USE_SHIZUKU_TERMINAL, enabled).apply()
    }

    /**
     * Shizuku 安装是否使用“非 ADB 后端”。
     * 开启后安装会话由本应用自身 UID 创建，仅批准挂起会话时借用 Shizuku 权限，
     * 以避免部分 ROM 针对 shell 来源安装弹出的确认框。
     */
    fun isShizukuNonAdbEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_USE_SHIZUKU_NON_ADB, false)

    fun setShizukuNonAdbEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_USE_SHIZUKU_NON_ADB, enabled).apply()
    }

    /** 指定授权模式是否被全局开关启用 */
    fun isModeEnabled(context: Context, mode: PrivilegeMode): Boolean = when (mode) {
        PrivilegeMode.SHIZUKU -> isShizukuEnabled(context)
        PrivilegeMode.DHIZUKU -> isDhizukuEnabled(context)
    }

    /** 旧版单一开关的取值，作为两个新开关的默认值，实现平滑迁移 */
    private fun legacyPrivilegedDefault(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LEGACY_USE_PRIVILEGED, true)

    /**
     * 切换到另一个授权器
     */
    fun switchMode(context: Context): PrivilegeMode {
        val currentMode = getCurrentMode(context)
        val newMode = when (currentMode) {
            PrivilegeMode.SHIZUKU -> PrivilegeMode.DHIZUKU
            PrivilegeMode.DHIZUKU -> PrivilegeMode.SHIZUKU
        }
        saveCurrentMode(context, newMode)
        return newMode
    }

    /**
     * 初始化权限系统
     */
    fun initialize(context: Context) {
        val currentMode = getCurrentMode(context)
        getStatus(context, currentMode)
    }
}
