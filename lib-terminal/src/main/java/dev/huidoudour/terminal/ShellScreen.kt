package dev.huidoudour.terminal

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.huidoudour.icons.R as IconRes
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

/**
 * 终端 Shell 页面 - 类似 Termux 的全屏终端模拟器
 *
 * 功能:
 * - 基于 PTY + TerminalEmulator 的完整终端模拟
 * - 直接键盘输入 (光标闪烁、方向键、Ctrl组合等)
 * - ANSI 颜色/样式渲染
 * - 功能键工具栏
 * - 命令历史/书签/快速命令
 */
@Composable
fun ShellScreen(
    viewModel: ShellViewModel = viewModel()
) {
    val context = LocalContext.current

    // 进入终端页时确保会话模式与「终端使用 Shizuku」开关一致 (开关变更后重建会话)
    LaunchedEffect(Unit) {
        viewModel.ensureSessionUpToDate()
    }

    var showQuickCommandsDialog by remember { mutableStateOf(false) }
    // 终端字体: 功能键栏按钮循环切换并持久化
    var terminalFont by remember { mutableStateOf(TerminalFont.current(context)) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 功能键栏（移至顶部，含保存按钮）
            Spacer(modifier = Modifier.height(4.dp))
            FunctionKeysRow(
                onCtrlC = { viewModel.sendCtrlC() },
                onCtrlD = { viewModel.sendCtrlD() },
                onEsc = { viewModel.sendEscape() },
                onTab = { viewModel.sendTab() },
                onClearScreen = { viewModel.clearScreen() },
                onCopy = { viewModel.copyOutput() },
                onQuickCommands = { showQuickCommandsDialog = true },
                onCycleFont = {
                    val next = TerminalFont.next(terminalFont)
                    terminalFont = next
                    TerminalFont.save(context, next)
                    Toast.makeText(context, context.getString(R.string.font_switched, next.displayName), Toast.LENGTH_SHORT).show()
                },
                currentFontName = terminalFont.displayName,
                onSave = {
                    val result = viewModel.saveOutput(context)
                    if (result.isSuccess) {
                        val file = result.getOrNull()!!
                        try {
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(
                                    context, "${context.packageName}.provider", file
                                ))
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(shareIntent, context.getString(R.string.share_output_title)))
                        } catch (e: Exception) {
                            Toast.makeText(context, context.getString(R.string.share_failed, e.message), Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        Toast.makeText(context, context.getString(R.string.save_failed), Toast.LENGTH_SHORT).show()
                    }
                }
            )
            Spacer(modifier = Modifier.height(4.dp))

            // 终端视图 (填充剩余空间)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                ) {
                    TerminalView(
                        terminal = viewModel.terminal,
                        onKeyInput = { bytes -> viewModel.sendKeyInput(bytes) },
                        font = terminalFont,
                        onTerminalSizeChanged = viewModel::setTerminalSize,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(4.dp)
                            // 同心内圆角 = 外圆角 16dp - 内边距 4dp，避免黑底直角顶进外层圆角
                            .clip(RoundedCornerShape(12.dp))
                    )
                }
            }

        }
    }

    // 快速命令对话框
    if (showQuickCommandsDialog) {
        QuickCommandsDialog(
            onDismiss = { showQuickCommandsDialog = false },
            onSelectCommand = { cmd ->
                viewModel.sendKeyInput((cmd + "\n").toByteArray(Charsets.UTF_8))
                showQuickCommandsDialog = false
            }
        )
    }
}

@Composable
fun FunctionKeysRow(
    onCtrlC: () -> Unit,
    onCtrlD: () -> Unit,
    onEsc: () -> Unit,
    onTab: () -> Unit,
    onClearScreen: () -> Unit,
    onCopy: () -> Unit,
    onQuickCommands: () -> Unit,
    onSave: () -> Unit,
    onCycleFont: () -> Unit,
    currentFontName: String
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FunctionKeyButton(text = stringResource(R.string.btn_shell_cancel),
                tooltip = stringResource(R.string.btn_shell_cancel_desc),
                onClick = onCtrlC, textColor = MaterialTheme.colorScheme.error)
            FunctionKeyButton(text = stringResource(R.string.btn_shell_close),
                tooltip = stringResource(R.string.btn_shell_close_desc),
                onClick = onCtrlD, textColor = MaterialTheme.colorScheme.error)
            FunctionKeyButton(text = stringResource(R.string.btn_shell_esc),
                tooltip = stringResource(R.string.btn_shell_esc_desc), onClick = onEsc)
            FunctionKeyButton(text = stringResource(R.string.btn_shell_tab),
                tooltip = stringResource(R.string.btn_shell_tab_desc), onClick = onTab)
            FunctionKeyButton(icon = painterResource(IconRes.drawable.ic_shell_clear),
                tooltip = stringResource(R.string.btn_shell_clear_desc),
                onClick = onClearScreen)
            FunctionKeyButton(icon = painterResource(IconRes.drawable.ic_shell_copy),
                tooltip = stringResource(R.string.btn_shell_copy_desc), onClick = onCopy)
            FunctionKeyButton(icon = painterResource(IconRes.drawable.ic_shell_quick),
                tooltip = stringResource(R.string.btn_shell_quick_desc), onClick = onQuickCommands)
            FunctionKeyButton(icon = painterResource(IconRes.drawable.ic_shell_save),
                tooltip = stringResource(R.string.btn_shell_save_desc), onClick = onSave)
            FunctionKeyButton(text = "Aa",
                tooltip = stringResource(R.string.btn_shell_font_desc, currentFontName),
                onClick = onCycleFont)
        }
    }
}

@Composable
fun FunctionKeyButton(
    tooltip: String,
    onClick: () -> Unit,
    text: String = "",
    icon: Painter? = null,
    textColor: Color = MaterialTheme.colorScheme.onSecondaryContainer
) {
    var showTip by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            // 不获取焦点: 避免点击功能键时抢走隐藏输入框焦点 (导致 IME 收起/提交挂起组合文本而产生额外字符)
            .focusProperties { canFocus = false }
            .height(36.dp)
            .width(if (text.length > 2) 54.dp else 44.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            // 长按功能键: 在按钮下方浮现用途气泡
            .combinedClickable(
                onClick = onClick,
                onLongClick = { showTip = true }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (icon != null) {
            // 与其他图标一致：XML 仅定义黑色描边，由主题前景色 tint 着色，日夜自适应。
            Icon(
                painter = icon,
                contentDescription = tooltip,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSecondaryContainer
            )
        } else {
            Text(
                text = text,
                fontSize = if (text.length > 2) 11.sp else 16.sp,
                color = textColor
            )
        }

        // 提示气泡: 悬浮于按钮下方, 约 2 秒后自动消失, 不拦截其他点击
        if (showTip) {
            LaunchedEffect(true) {
                delay(2.seconds)
                showTip = false
            }
            val density = LocalDensity.current
            Popup(
                alignment = Alignment.TopStart,
                offset = IntOffset(0, with(density) { 40.dp.toPx().toInt() })
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    modifier = Modifier.widthIn(max = 220.dp)
                ) {
                    Text(
                        text = tooltip,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}

// ============ Dialogs ============

@Composable
fun ShellHistoryDialog(
    onDismiss: () -> Unit,
    onSelectCommand: (String) -> Unit
) {
    val history = remember { ShellExecutor.CommandHistory.getAll() }
    val reversedHistory = remember(history) { history.reversed() }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                text = stringResource(R.string.content_description_history),
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            if (history.isEmpty()) {
                Text(
                    text = stringResource(R.string.no_command_history),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    items(reversedHistory) { cmd ->
                        Text(
                            text = cmd,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectCommand(cmd) }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                            style = TextStyle(
                                fontSize = 14.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.close))
            }
        }
    )
}

@Composable
fun ShellBookmarksDialog(
    context: Context,
    onDismiss: () -> Unit,
    onSelectCommand: (String) -> Unit
) {
    var bookmarks by remember { mutableStateOf(CommandBookmarks.getBookmarks(context)) }
    var showAddDialog by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.content_description_bookmarks),
                    fontWeight = FontWeight.SemiBold
                )
                IconButton(onClick = { showAddDialog = true }) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.add_bookmark_action))
                }
            }
        },
        text = {
            if (bookmarks.isEmpty()) {
                Text(
                    text = stringResource(R.string.no_bookmarks_saved),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    items(bookmarks) { cmd ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectCommand(cmd) }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = cmd,
                                modifier = Modifier.weight(1f),
                                style = TextStyle(
                                    fontSize = 14.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            )
                            IconButton(
                                onClick = {
                                    CommandBookmarks.removeBookmark(context, cmd)
                                    bookmarks = CommandBookmarks.getBookmarks(context)
                                }
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = stringResource(R.string.remove_bookmark_action),
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.close))
            }
        }
    )

    if (showAddDialog) {
        val newBookmarkState = rememberTextFieldState()
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            shape = RoundedCornerShape(20.dp),
            title = { Text(stringResource(R.string.add_bookmark_title), fontWeight = FontWeight.SemiBold) },
            text = {
                BasicTextField(
                    state = newBookmarkState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(12.dp),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = TextStyle(
                        fontSize = 14.sp,
                        fontFamily = FontFamily.Monospace
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    decorator = { innerTextField ->
                        Box {
                            if (newBookmarkState.text.isEmpty()) {
                                Text(
                                    stringResource(R.string.enter_command_bookmark_hint),
                                    style = TextStyle(
                                        fontSize = 14.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                )
                            }
                            innerTextField()
                        }
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val newBookmark = newBookmarkState.text.toString().trim()
                    if (newBookmark.isNotEmpty()) {
                        CommandBookmarks.addBookmark(context, newBookmark)
                        bookmarks = CommandBookmarks.getBookmarks(context)
                    }
                    showAddDialog = false
                }) {
                    Text(stringResource(R.string.ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
fun QuickCommandsDialog(
    onDismiss: () -> Unit,
    onSelectCommand: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                text = stringResource(R.string.quick_commands),
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            LazyColumn(modifier = Modifier.fillMaxWidth()) {
                val commands = ShellExecutor.QuickCommands.COMMANDS
                val names = ShellExecutor.QuickCommands.COMMAND_NAMES
                items(commands.indices.toList()) { index ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectCommand(commands[index]) }
                            .padding(vertical = 10.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Star,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = names[index],
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = commands[index],
                                style = TextStyle(
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.close))
            }
        }
    )
}
