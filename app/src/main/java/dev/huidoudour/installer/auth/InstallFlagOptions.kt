package dev.huidoudour.installer.auth

import android.content.Context
import android.os.Build
import dev.huidoudour.installer.R

/**
 * 可自定义的 APK 安装标志。
 *
 * 设计参考 InstallWithOptions 的 InstallOption 与 InstallerX-Revived 的 InstallOption：
 * 选中项以位掩码持久化在 app_settings 中，安装时与单次安装所需的标志合并，
 * 同时适用于 Shizuku / Dhizuku 的 PackageInstaller 会话与 pm 命令回退路径。
 */
object InstallFlagOptions {

    private const val PREFS_NAME = "app_settings"
    private const val KEY_CUSTOM_FLAGS = "custom_install_flags"

    // 旧版快速开关：安装页「允许安装测试包 (-t)」，继续保留以兼容已有配置
    private const val KEY_ALLOW_TEST_PACKAGES = "allow_test_packages"

    const val INSTALL_REPLACE_EXISTING = 0x00000002
    const val INSTALL_ALLOW_TEST = 0x00000004
    const val INSTALL_FROM_ADB = 0x00000020
    const val INSTALL_ALL_USERS = 0x00000040
    const val INSTALL_ALLOW_DOWNGRADE = 0x00000080
    const val INSTALL_GRANT_ALL_REQUESTED_PERMISSIONS = 0x00000100
    const val INSTALL_DONT_KILL_APP = 0x00001000
    const val INSTALL_FULL_APP = 0x00004000
    const val INSTALL_DISABLE_VERIFICATION = 0x00080000
    const val INSTALL_BYPASS_LOW_TARGET_SDK_BLOCK = 0x01000000

    /**
     * @param value PackageManager 隐藏常量中的 installFlags 位
     * @param minSdk 该标志在系统中开始生效的版本
     */
    enum class Flag(
        val value: Int,
        val minSdk: Int = Build.VERSION_CODES.BASE,
        val labelRes: Int,
        val descriptionRes: Int,
    ) {
        AllUsers(
            value = INSTALL_ALL_USERS,
            labelRes = R.string.install_flag_all_users,
            descriptionRes = R.string.install_flag_all_users_desc,
        ),
        AllowDowngrade(
            value = INSTALL_ALLOW_DOWNGRADE,
            labelRes = R.string.install_flag_allow_downgrade,
            descriptionRes = R.string.install_flag_allow_downgrade_desc,
        ),
        DontKillApp(
            value = INSTALL_DONT_KILL_APP,
            minSdk = Build.VERSION_CODES.N,
            labelRes = R.string.install_flag_dont_kill_app,
            descriptionRes = R.string.install_flag_dont_kill_app_desc,
        ),
        FullApp(
            value = INSTALL_FULL_APP,
            minSdk = Build.VERSION_CODES.O,
            labelRes = R.string.install_flag_full_app,
            descriptionRes = R.string.install_flag_full_app_desc,
        ),
        DisableVerification(
            value = INSTALL_DISABLE_VERIFICATION,
            minSdk = Build.VERSION_CODES.Q,
            labelRes = R.string.install_flag_disable_verification,
            descriptionRes = R.string.install_flag_disable_verification_desc,
        ),
        BypassLowTargetSdkBlock(
            value = INSTALL_BYPASS_LOW_TARGET_SDK_BLOCK,
            minSdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            labelRes = R.string.install_flag_bypass_low_target_sdk,
            descriptionRes = R.string.install_flag_bypass_low_target_sdk_desc,
        ),
        ;

        val isSupported: Boolean get() = Build.VERSION.SDK_INT >= minSdk
    }

    /** 当前系统可用的标志（低于 minSdk 的项不展示、也不会写入会话）。 */
    val supportedFlags: List<Flag> get() = Flag.entries.filter { it.isSupported }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun supportedMask(): Int =
        supportedFlags.fold(0) { mask, flag -> mask or flag.value }

    /** 读取用户选中的标志掩码，并过滤掉当前系统不支持的位。 */
    fun loadMask(context: Context): Int =
        prefs(context).getInt(KEY_CUSTOM_FLAGS, 0) and supportedMask()

    /** 写入标志掩码（同样过滤不支持位，避免旧配置影响低版本设备）。 */
    fun saveMask(context: Context, mask: Int) {
        prefs(context).edit().putInt(KEY_CUSTOM_FLAGS, mask and supportedMask()).apply()
    }

    /** 切换单个标志。 */
    fun withFlag(mask: Int, flag: Flag, enabled: Boolean): Int =
        if (enabled) mask or flag.value else mask and flag.value.inv()

    /** 安装页快速开关：允许安装测试包 (-t)。 */
    fun isAllowTestPackagesEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ALLOW_TEST_PACKAGES, false)

    /**
     * 合并出最终写入 SessionParams.installFlags 的位掩码。
     *
     * @param replaceExisting 覆盖安装
     * @param grantPermissions 自动授予运行时权限
     * @param allowDowngrade 本次安装检测到降级
     */
    fun buildSessionFlags(
        context: Context,
        replaceExisting: Boolean,
        grantPermissions: Boolean,
        allowDowngrade: Boolean,
    ): Int {
        var flags = loadMask(context)
        if (replaceExisting) flags = flags or INSTALL_REPLACE_EXISTING
        if (grantPermissions) flags = flags or INSTALL_GRANT_ALL_REQUESTED_PERMISSIONS
        if (allowDowngrade) flags = flags or INSTALL_ALLOW_DOWNGRADE
        if (isAllowTestPackagesEnabled(context)) flags = flags or INSTALL_ALLOW_TEST
        return flags
    }

    /** pm 命令的 --user 参数：选中「为所有用户安装」时安装到全部用户。 */
    fun userArgument(context: Context): String =
        if (loadMask(context) and INSTALL_ALL_USERS != 0) "--user all" else "--user 0"

    /**
     * pm install / install-create 可用的附加参数（含前导空格，空串表示无参数）。
     * 只输出当前系统支持的选项，未知选项会导致整个命令解析失败。
     */
    fun shellFlags(
        context: Context,
        replaceExisting: Boolean,
        grantPermissions: Boolean,
        allowDowngrade: Boolean,
    ): String {
        val mask = loadMask(context)
        val args = mutableListOf<String>()
        if (replaceExisting) args += "-r"
        if (allowDowngrade || mask and INSTALL_ALLOW_DOWNGRADE != 0) args += "-d"
        if (grantPermissions) args += "-g"
        if (isAllowTestPackagesEnabled(context)) args += "-t"
        if (mask and INSTALL_DONT_KILL_APP != 0) args += "--dont-kill"
        if (mask and INSTALL_FULL_APP != 0) args += "--full"
        if (mask and INSTALL_DISABLE_VERIFICATION != 0) args += "--skip-verification"
        if (mask and INSTALL_BYPASS_LOW_TARGET_SDK_BLOCK != 0) args += "--bypass-low-target-sdk-block"

        return args.joinToString(separator = " ").let { if (it.isEmpty()) "" else " $it" }
    }
}
