package dev.huidoudour.installer.auth

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import rikka.shizuku.Shizuku

/**
 * 「指定用户安装」配置与系统用户列表读取。
 *
 * 仅 Shizuku 的 shell 会话后端支持跨用户安装：安装会话经 ShizukuBinderWrapper 以
 * shell 身份创建，可为目标 userId 建立会话；非 ADB 后端（应用自建会话）受系统跨用户
 * 权限限制只能安装到应用所在用户，Dhizuku 后端同样不支持指定用户。
 *
 * 目标用户除具体 userId 外还支持「所有用户」（[ALL_USERS_ID]）：会话宿主仍为当前用户，
 * 安装时会声明 INSTALL_ALL_USERS 或使用 `--user all`。
 */
object InstallUserOptions {

    private const val PREFS_NAME = "app_settings"
    private const val KEY_ENABLE_CUSTOM_USER = "enable_custom_install_user"
    private const val KEY_TARGET_USER_ID = "target_install_user_id"
    private const val KEY_TARGET_USER_NAME = "target_install_user_name"

    /** 「所有用户」伪目标 userId（真实用户 id 均非负），安装时映射为 INSTALL_ALL_USERS / `--user all`。 */
    const val ALL_USERS_ID = -1

    /** 系统用户（`pm list users` 解析结果） */
    data class SystemUser(val id: Int, val name: String)

    /** 判断目标 userId 是否为「所有用户」。 */
    fun isAllUsers(userId: Int): Boolean = userId == ALL_USERS_ID

    /** 当前本应用运行所在的用户 id（多用户 / 工作资料下应用自身也可能不在用户 0） */
    fun currentUserId(): Int = Process.myUid() / 100000

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLE_CUSTOM_USER, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLE_CUSTOM_USER, enabled).apply()
    }

    /** 目标安装用户 id，未选择过时默认当前用户 */
    fun getTargetUserId(context: Context): Int =
        prefs(context).getInt(KEY_TARGET_USER_ID, currentUserId())

    /** 目标安装用户名称（仅用于界面展示，未知时为空串） */
    fun getTargetUserName(context: Context): String =
        prefs(context).getString(KEY_TARGET_USER_NAME, "").orEmpty()

    fun setTargetUser(context: Context, userId: Int, userName: String) {
        prefs(context).edit()
            .putInt(KEY_TARGET_USER_ID, userId)
            .putString(KEY_TARGET_USER_NAME, userName)
            .apply()
    }

    /**
     * 启用「指定用户安装」时返回目标 userId（可能为 [ALL_USERS_ID]），未启用返回 null。
     * 各安装后端在返回 null 时保持原有的默认用户行为。
     */
    fun customTargetUserId(context: Context): Int? =
        if (isEnabled(context)) getTargetUserId(context) else null

    /**
     * 通过 Shizuku 的 shell 命令读取系统用户列表。
     * @return 用户列表；Shizuku 未运行 / 未授权 / 解析失败时返回 null
     */
    fun fetchUsers(context: Context): List<SystemUser>? {
        return try {
            if (!Shizuku.pingBinder() ||
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
            ) {
                return null
            }
            val output = ShizukuInstallHelper.executeCommand(context, "pm list users")
            parseUsers(output).ifEmpty { null }
        } catch (_: Exception) {
            null
        }
    }

    /** 解析 `pm list users` 输出中的 `UserInfo{<id>:<name>:<flags>}` 行。 */
    internal fun parseUsers(output: String): List<SystemUser> {
        val pattern = Regex("""UserInfo\{(\d+):(.*?):[0-9a-fA-F]+\}""")
        return pattern.findAll(output)
            .mapNotNull { match ->
                val id = match.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                SystemUser(id, match.groupValues[2])
            }
            .distinctBy { it.id }
            .sortedBy { it.id }
            .toList()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
