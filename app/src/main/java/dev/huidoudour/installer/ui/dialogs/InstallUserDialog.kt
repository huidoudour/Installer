package dev.huidoudour.installer.ui.dialogs

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import dev.huidoudour.installer.R
import dev.huidoudour.installer.auth.InstallUserOptions
import dev.huidoudour.installer.util.LogManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 紧凑单选按钮：关闭 Material3 默认 48dp 最小触摸区并限制尺寸，
 * 以压缩列表行的垂直间距（整行本身可点击，触控区域仍为整行宽）。
 */
@Composable
private fun CompactUserRadioButton(
    selected: Boolean,
    onClick: () -> Unit
) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        RadioButton(
            selected = selected,
            onClick = onClick,
            modifier = Modifier.size(24.dp)
        )
    }
}

/**
 * 安装用户选项行：单选按钮 + 标题 + 副标题，整行可点击。
 */
@Composable
private fun UserOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CompactUserRadioButton(selected = selected, onClick = onClick)
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * 安装用户选择对话框：通过 Shizuku shell 读取系统用户列表（pm list users），
 * 供「指定用户安装」选择目标用户；列表顶部固定提供「所有用户」选项。
 */
@Composable
fun InstallUserDialog(
    context: Context,
    selectedUserId: Int,
    onDismiss: () -> Unit,
    onConfirmed: (userId: Int, userName: String) -> Unit
) {
    val currentUserId = remember { InstallUserOptions.currentUserId() }
    var users by remember { mutableStateOf<List<InstallUserOptions.SystemUser>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(selectedUserId) }

    // 通过 Shizuku shell 读取系统用户列表（pm list users）
    LaunchedEffect(Unit) {
        val result = withContext(Dispatchers.IO) { InstallUserOptions.fetchUsers(context) }
        loaded = true
        if (result == null) {
            loadFailed = true
        } else {
            users = result
            // 已保存的目标用户可能已被移除（「所有用户」不属于用户列表，跳过校验）：
            // 回退到当前用户或列表首项
            if (!InstallUserOptions.isAllUsers(selected) && users.none { it.id == selected }) {
                selected = if (users.any { it.id == currentUserId }) currentUserId else users.first().id
            }
        }
    }

    val chosen = when {
        !loaded || loadFailed -> null
        InstallUserOptions.isAllUsers(selected) ->
            InstallUserOptions.SystemUser(InstallUserOptions.ALL_USERS_ID, "")
        else -> users.firstOrNull { it.id == selected }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 6.dp
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                Text(
                    text = stringResource(R.string.install_user_select_title),
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp,
                    modifier = Modifier.padding(bottom = 12.dp)
                )

                when {
                    !loaded -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = stringResource(R.string.install_user_loading),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    loadFailed || users.isEmpty() -> {
                        Text(
                            text = stringResource(R.string.install_user_load_unavailable),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    }

                    else -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 280.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            // 「所有用户」：不绑定具体 userId，安装时声明 INSTALL_ALL_USERS / --user all
                            UserOptionRow(
                                title = stringResource(R.string.install_user_all_users),
                                subtitle = stringResource(R.string.install_user_all_users_desc),
                                selected = InstallUserOptions.isAllUsers(selected),
                                onClick = {
                                    selected = InstallUserOptions.ALL_USERS_ID
                                    LogManager.getInstance().addLog(
                                        "Install user option selected: All users (id=${InstallUserOptions.ALL_USERS_ID})",
                                        "Install UI"
                                    )
                                }
                            )
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 2.dp),
                                color = MaterialTheme.colorScheme.outlineVariant
                            )
                            users.forEachIndexed { index, user ->
                                UserOptionRow(
                                    title = if (user.id == currentUserId) {
                                        "${user.name} (${stringResource(R.string.install_user_current_tag)})"
                                    } else {
                                        user.name
                                    },
                                    subtitle = "ID: ${user.id}",
                                    selected = selected == user.id,
                                    onClick = {
                                        selected = user.id
                                        LogManager.getInstance().addLog(
                                            "Install user option selected: ${user.name} (id=${user.id})",
                                            "Install UI"
                                        )
                                    }
                                )
                                if (index < users.lastIndex) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(vertical = 2.dp),
                                        color = MaterialTheme.colorScheme.outlineVariant
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = {
                        LogManager.getInstance().addLog("Install user selection cancelled", "Install UI")
                        onDismiss()
                    }) {
                        Text(stringResource(R.string.cancel))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    TextButton(
                        enabled = loaded && chosen != null,
                        onClick = {
                            val user = chosen ?: return@TextButton
                            LogManager.getInstance().addLog(
                                "Install user selection confirmed: ${user.name} (id=${user.id})",
                                "Install UI"
                            )
                            onConfirmed(user.id, user.name)
                        }
                    ) {
                        Text(stringResource(R.string.ok))
                    }
                }
            }
        }
    }
}
