package dev.huidoudour.installer.auth

import android.content.Context
import android.os.Build
import dev.huidoudour.installer.R

/**
 * 可自定义的 APK 安装标志。
 *
 * 设计参考 InstallWithOptions 的 InstallOption 与 InstallerX-Revived 的 InstallOption：
 * 选中项按标志名持久化在 app_settings 中，安装时与单次安装所需的标志合并，
 * 同时适用于 Shizuku / Dhizuku 的 PackageInstaller 会话与 pm 命令回退路径。
 *
 * 之所以按标志名而不是位掩码持久化，是因为部分系统版本之间存在复用同一位的标志
 * （例如 0x00800000 在 Android 10-11 表示 DRY_RUN，在 Android 14+ 表示
 * DISABLE_ALLOWED_APEX_UPDATE_CHECK），按名字记录可以避免跨版本误读。
 */
object InstallFlagOptions {

    private const val PREFS_NAME = "app_settings"

    /** 当前格式：已启用标志名的字符串集合。 */
    private const val KEY_ENABLED_FLAGS = "enabled_install_flag_names"

    /** 旧格式：位掩码，仅用于迁移历史配置。 */
    private const val KEY_CUSTOM_FLAGS = "custom_install_flags"

    // 旧版快速开关：安装页「允许安装测试包 (-t)」，继续保留以兼容已有配置
    private const val KEY_ALLOW_TEST_PACKAGES = "allow_test_packages"

    const val INSTALL_REPLACE_EXISTING = 0x00000002
    const val INSTALL_ALLOW_TEST = 0x00000004
    const val INSTALL_EXTERNAL = 0x00000008
    const val INSTALL_INTERNAL = 0x00000010
    const val INSTALL_FROM_ADB = 0x00000020
    const val INSTALL_ALL_USERS = 0x00000040
    const val INSTALL_REQUEST_DOWNGRADE = 0x00000080
    const val INSTALL_GRANT_ALL_REQUESTED_PERMISSIONS = 0x00000100
    const val INSTALL_INSTANT_APP = 0x00000800
    const val INSTALL_DONT_KILL_APP = 0x00001000
    const val INSTALL_FULL_APP = 0x00004000
    const val INSTALL_ALLOCATE_AGGRESSIVE = 0x00008000
    const val INSTALL_VIRTUAL_PRELOAD = 0x00010000
    const val INSTALL_APEX = 0x00020000
    const val INSTALL_ENABLE_ROLLBACK = 0x00040000
    const val INSTALL_DISABLE_VERIFICATION = 0x00080000
    const val INSTALL_ALLOW_DOWNGRADE = 0x00100000
    const val INSTALL_STAGED = 0x00200000
    const val INSTALL_ALL_WHITELIST_RESTRICTED_PERMISSIONS = 0x00400000
    const val INSTALL_DISABLE_ALLOWED_APEX_UPDATE_CHECK = 0x00800000
    const val INSTALL_DRY_RUN = 0x00800000
    const val INSTALL_BYPASS_LOW_TARGET_SDK_BLOCK = 0x01000000
    const val INSTALL_REQUEST_UPDATE_OWNERSHIP = 1 shl 25
    const val INSTALL_FROM_MANAGED_USER_OR_PROFILE = 1 shl 26
    const val INSTALL_IGNORE_DEXOPT_PROFILE = 1 shl 28

    /** 标志分组，用于实验功能页分区展示。 */
    enum class Category(val labelRes: Int) {
        Storage(R.string.install_flag_category_storage),
        Behavior(R.string.install_flag_category_behavior),
        System(R.string.install_flag_category_system),
        Modern(R.string.install_flag_category_modern),
    }

    /**
     * @param value 写入 PackageManager / SessionParams 的基础 installFlags 位
     * @param minSdk 该标志在系统中开始生效的版本
     * @param maxSdk 该标志在系统中最后生效的版本（之后不再适用）
     * @param shellOption pm install-create 对应的命令行参数，null 表示只能走会话位
     */
    enum class Flag(
        val value: Int,
        val minSdk: Int = Build.VERSION_CODES.BASE,
        val maxSdk: Int = Int.MAX_VALUE,
        val category: Category = Category.Behavior,
        val shellOption: String? = null,
        val labelRes: Int,
        val descriptionRes: Int,
    ) {
        Internal(
            value = INSTALL_INTERNAL,
            category = Category.Storage,
            shellOption = "-f",
            labelRes = R.string.install_flag_internal,
            descriptionRes = R.string.install_flag_internal_desc,
        ),
        External(
            value = INSTALL_EXTERNAL,
            maxSdk = Build.VERSION_CODES.P,
            category = Category.Storage,
            shellOption = "-s",
            labelRes = R.string.install_flag_external,
            descriptionRes = R.string.install_flag_external_desc,
        ),
        AllUsers(
            value = INSTALL_ALL_USERS,
            labelRes = R.string.install_flag_all_users,
            descriptionRes = R.string.install_flag_all_users_desc,
        ),
        AllowDowngrade(
            value = INSTALL_REQUEST_DOWNGRADE,
            shellOption = "-d",
            labelRes = R.string.install_flag_allow_downgrade,
            descriptionRes = R.string.install_flag_allow_downgrade_desc,
        ),
        GrantAllRequestedPermissions(
            value = INSTALL_GRANT_ALL_REQUESTED_PERMISSIONS,
            shellOption = "-g",
            labelRes = R.string.install_flag_grant_permissions,
            descriptionRes = R.string.install_flag_grant_permissions_desc,
        ),
        DontKillApp(
            value = INSTALL_DONT_KILL_APP,
            minSdk = Build.VERSION_CODES.N,
            shellOption = "--dont-kill",
            labelRes = R.string.install_flag_dont_kill_app,
            descriptionRes = R.string.install_flag_dont_kill_app_desc,
        ),
        InstantApp(
            value = INSTALL_INSTANT_APP,
            minSdk = Build.VERSION_CODES.N,
            shellOption = "--instant",
            labelRes = R.string.install_flag_instant_app,
            descriptionRes = R.string.install_flag_instant_app_desc,
        ),
        FullApp(
            value = INSTALL_FULL_APP,
            minSdk = Build.VERSION_CODES.O,
            shellOption = "--full",
            labelRes = R.string.install_flag_full_app,
            descriptionRes = R.string.install_flag_full_app_desc,
        ),
        AllocateAggressive(
            value = INSTALL_ALLOCATE_AGGRESSIVE,
            minSdk = Build.VERSION_CODES.O,
            labelRes = R.string.install_flag_allocate_aggressive,
            descriptionRes = R.string.install_flag_allocate_aggressive_desc,
        ),
        VirtualPreload(
            value = INSTALL_VIRTUAL_PRELOAD,
            minSdk = Build.VERSION_CODES.O_MR1,
            shellOption = "--preload",
            labelRes = R.string.install_flag_virtual_preload,
            descriptionRes = R.string.install_flag_virtual_preload_desc,
        ),
        FromAdb(
            value = INSTALL_FROM_ADB,
            category = Category.System,
            labelRes = R.string.install_flag_from_adb,
            descriptionRes = R.string.install_flag_from_adb_desc,
        ),
        Apex(
            value = INSTALL_APEX,
            minSdk = Build.VERSION_CODES.Q,
            category = Category.System,
            shellOption = "--apex",
            labelRes = R.string.install_flag_apex,
            descriptionRes = R.string.install_flag_apex_desc,
        ),
        EnableRollback(
            value = INSTALL_ENABLE_ROLLBACK,
            minSdk = Build.VERSION_CODES.Q,
            category = Category.System,
            shellOption = "--enable-rollback",
            labelRes = R.string.install_flag_enable_rollback,
            descriptionRes = R.string.install_flag_enable_rollback_desc,
        ),
        DisableVerification(
            value = INSTALL_DISABLE_VERIFICATION,
            minSdk = Build.VERSION_CODES.Q,
            category = Category.System,
            shellOption = "--skip-verification",
            labelRes = R.string.install_flag_disable_verification,
            descriptionRes = R.string.install_flag_disable_verification_desc,
        ),
        Staged(
            value = INSTALL_STAGED,
            minSdk = Build.VERSION_CODES.Q,
            category = Category.System,
            shellOption = "--staged",
            labelRes = R.string.install_flag_staged,
            descriptionRes = R.string.install_flag_staged_desc,
        ),
        DryRun(
            value = INSTALL_DRY_RUN,
            minSdk = Build.VERSION_CODES.Q,
            maxSdk = Build.VERSION_CODES.R,
            category = Category.System,
            labelRes = R.string.install_flag_dry_run,
            descriptionRes = R.string.install_flag_dry_run_desc,
        ),
        AllWhitelistRestrictedPermissions(
            value = INSTALL_ALL_WHITELIST_RESTRICTED_PERMISSIONS,
            minSdk = Build.VERSION_CODES.S,
            category = Category.System,
            labelRes = R.string.install_flag_restricted_permissions,
            descriptionRes = R.string.install_flag_restricted_permissions_desc,
        ),
        DisableAllowedApexUpdateCheck(
            value = INSTALL_DISABLE_ALLOWED_APEX_UPDATE_CHECK,
            minSdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            category = Category.System,
            labelRes = R.string.install_flag_disable_apex_update_check,
            descriptionRes = R.string.install_flag_disable_apex_update_check_desc,
        ),
        BypassLowTargetSdkBlock(
            value = INSTALL_BYPASS_LOW_TARGET_SDK_BLOCK,
            minSdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            category = Category.System,
            shellOption = "--bypass-low-target-sdk-block",
            labelRes = R.string.install_flag_bypass_low_target_sdk,
            descriptionRes = R.string.install_flag_bypass_low_target_sdk_desc,
        ),
        RequestUpdateOwnership(
            value = INSTALL_REQUEST_UPDATE_OWNERSHIP,
            minSdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            category = Category.Modern,
            shellOption = "--update-ownership",
            labelRes = R.string.install_flag_update_ownership,
            descriptionRes = R.string.install_flag_update_ownership_desc,
        ),
        FromManagedUserOrProfile(
            value = INSTALL_FROM_MANAGED_USER_OR_PROFILE,
            minSdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            category = Category.Modern,
            labelRes = R.string.install_flag_managed_profile,
            descriptionRes = R.string.install_flag_managed_profile_desc,
        ),
        IgnoreDexoptProfile(
            value = INSTALL_IGNORE_DEXOPT_PROFILE,
            minSdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            category = Category.Modern,
            shellOption = "--ignore-dexopt-profile",
            labelRes = R.string.install_flag_ignore_dexopt,
            descriptionRes = R.string.install_flag_ignore_dexopt_desc,
        ),
        ;

        val isSupported: Boolean get() = Build.VERSION.SDK_INT in minSdk..maxSdk

        /**
         * 实际写入 SessionParams.installFlags 的位。
         * Android 10 起降级安装需要同时声明「请求降级」与「允许降级」两位。
         */
        fun sessionBits(): Int =
            if (this == AllowDowngrade && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                value or INSTALL_ALLOW_DOWNGRADE
            } else {
                value
            }
    }

    /** 当前系统可用的标志（低于 minSdk 或高于 maxSdk 的项不展示、也不会写入会话）。 */
    val supportedFlags: List<Flag> get() = Flag.entries.filter { it.isSupported }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * 读取已启用的标志集合。
     *
     * 首次读取旧版位掩码配置时会自动迁移为标志名集合；始终过滤当前系统不支持的标志。
     */
    fun enabledFlags(context: Context): Set<Flag> {
        val prefs = prefs(context)
        val names = prefs.getStringSet(KEY_ENABLED_FLAGS, null)
        if (names != null) {
            return Flag.entries.filterTo(linkedSetOf()) { it.name in names && it.isSupported }
        }

        val legacyMask = prefs.getInt(KEY_CUSTOM_FLAGS, 0)
        val migrated = Flag.entries.filterTo(linkedSetOf()) {
            it.isSupported && legacyMask and it.value != 0
        }
        saveFlags(context, migrated)
        return migrated
    }

    private fun saveFlags(context: Context, flags: Set<Flag>) {
        val mask = flags.fold(0) { acc, flag -> acc or flag.sessionBits() }
        prefs(context).edit()
            .putStringSet(KEY_ENABLED_FLAGS, flags.mapTo(mutableSetOf()) { it.name })
            // 同步旧格式，便于回退到旧版本后仍能恢复大部分配置
            .putInt(KEY_CUSTOM_FLAGS, mask)
            .apply()
    }

    /** 切换单个标志并立即持久化。 */
    fun setFlag(context: Context, flag: Flag, enabled: Boolean) {
        val flags = enabledFlags(context).toMutableSet()
        if (enabled && flag.isSupported) flags += flag else flags -= flag
        saveFlags(context, flags)
    }

    /** 清空全部高级安装标志。 */
    fun clearFlags(context: Context) {
        saveFlags(context, emptySet())
    }

    /** 当前已启用标志合并后的 installFlags 位掩码。 */
    fun enabledMask(context: Context): Int =
        enabledFlags(context).fold(0) { mask, flag -> mask or flag.sessionBits() }

    /** 兼容旧接口：读取过滤后的位掩码。 */
    fun loadMask(context: Context): Int = enabledMask(context)

    /** 兼容旧接口：按位掩码写入（存在跨版本复用位时可能无法区分，优先使用 [setFlag]）。 */
    fun saveMask(context: Context, mask: Int) {
        saveFlags(context, Flag.entries.filterTo(linkedSetOf()) {
            it.isSupported && mask and it.value != 0
        })
    }

    /** 兼容旧接口：在掩码上切换单个标志。 */
    fun withFlag(mask: Int, flag: Flag, enabled: Boolean): Int {
        val bits = flag.sessionBits()
        return if (enabled) mask or bits else mask and bits.inv()
    }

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
        var flags = enabledMask(context)
        if (replaceExisting) flags = flags or INSTALL_REPLACE_EXISTING
        if (grantPermissions) flags = flags or INSTALL_GRANT_ALL_REQUESTED_PERMISSIONS
        if (allowDowngrade) {
            flags = flags or INSTALL_REQUEST_DOWNGRADE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                flags = flags or INSTALL_ALLOW_DOWNGRADE
            }
        }
        if (isAllowTestPackagesEnabled(context)) flags = flags or INSTALL_ALLOW_TEST
        return flags
    }

    /**
     * Dhizuku 会话专用的 installFlags：在通用标志基础上强制移除自动授予运行时权限。
     *
     * Dhizuku 以设备/资料所有者应用的身份调用 PackageInstaller，不具备 shell / system
     * 才持有的 INSTALL_GRANT_RUNTIME_PERMISSIONS 权限，携带
     * INSTALL_GRANT_ALL_REQUESTED_PERMISSIONS 会让 createSession 直接抛出 SecurityException；
     * 即使用户在实验功能中手动启用了该标志也必须剔除。
     */
    fun buildDhizukuSessionFlags(
        context: Context,
        replaceExisting: Boolean,
        allowDowngrade: Boolean,
    ): Int = buildSessionFlags(
        context, replaceExisting, grantPermissions = false, allowDowngrade
    ) and INSTALL_GRANT_ALL_REQUESTED_PERMISSIONS.inv()

    /** pm 命令的 --user 参数：指定用户优先（「所有用户」映射为 all），其次「为所有用户安装」，默认 0。 */
    fun userArgument(context: Context): String {
        InstallUserOptions.customTargetUserId(context)?.let { userId ->
            return if (InstallUserOptions.isAllUsers(userId)) "--user all" else "--user $userId"
        }
        return if (Flag.AllUsers in enabledFlags(context)) "--user all" else "--user 0"
    }

    /**
     * pm install / install-create 可用的附加参数（含前导空格，空串表示无参数）。
     * 只输出当前系统支持的选项，未知选项会导致整个命令解析失败。
     */
    fun shellFlags(
        context: Context,
        replaceExisting: Boolean,
        grantPermissions: Boolean,
        allowDowngrade: Boolean,
    ): String = buildShellFlags(
        context, replaceExisting, grantPermissions, allowDowngrade, includeGrantAll = true
    )

    /**
     * Dhizuku 的 pm 命令附加参数：与 [buildDhizukuSessionFlags] 同理，
     * 不输出 -g（自动授予运行时权限需要 shell / system 权限，Dhizuku 不具备）。
     */
    fun dhizukuShellFlags(
        context: Context,
        replaceExisting: Boolean,
        allowDowngrade: Boolean,
    ): String = buildShellFlags(
        context, replaceExisting, grantPermissions = false, allowDowngrade, includeGrantAll = false
    )

    private fun buildShellFlags(
        context: Context,
        replaceExisting: Boolean,
        grantPermissions: Boolean,
        allowDowngrade: Boolean,
        includeGrantAll: Boolean,
    ): String {
        val enabled = enabledFlags(context)
        val args = mutableListOf<String>()
        if (replaceExisting) args += "-r"
        if (allowDowngrade || Flag.AllowDowngrade in enabled) args += "-d"
        if (includeGrantAll && (grantPermissions || Flag.GrantAllRequestedPermissions in enabled)) {
            args += "-g"
        }
        if (isAllowTestPackagesEnabled(context)) args += "-t"
        // AllUsers 通过 --user 参数处理，这里跳过；仅追加该标志自带的命令行选项
        supportedFlags.forEach { flag ->
            if (!includeGrantAll && flag == Flag.GrantAllRequestedPermissions) return@forEach
            val option = flag.shellOption ?: return@forEach
            if (flag in enabled && option !in args) args += option
        }

        return args.joinToString(separator = " ").let { if (it.isEmpty()) "" else " $it" }
    }
}
