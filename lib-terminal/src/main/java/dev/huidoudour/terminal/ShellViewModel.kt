package dev.huidoudour.terminal

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ShellViewModel(application: Application) : AndroidViewModel(application) {

    private val outputHandler = Handler(Looper.getMainLooper())

    override fun onCleared() {
        super.onCleared()
        ShellExecutor.destroyPtySession()
        outputHandler.removeCallbacksAndMessages(null)
    }

    private val context: Context get() = getApplication()

    // ====== 终端模拟器 ======
    val terminal: TerminalEmulator = TerminalEmulator(24, 80)

    var ptyMode by mutableStateOf(false)
        private set
    var ptySupported by mutableStateOf(true)
        private set

    /** 当前会话是否使用 Shizuku (pipe 模式需要本地回显, PTY 模式自带回显) */
    var usingShizuku by mutableStateOf(false)
        private set

    var ptyRowCount by mutableIntStateOf(24)
        private set
    var ptyColCount by mutableIntStateOf(80)
        private set

    private val pipeInput = PipeTerminalInput(
        terminal = terminal,
        write = ::sendRawKeyInput,
        // Shizuku 会话从 "/" 启动 (见 startShizukuSession), 补全按同一目录跟踪
        homeDir = "/",
        complete = { cwd, token, commandPosition ->
            ShellExecutor.completeShell(cwd, token, commandPosition)
        }
    )

    init {
        val welcome = buildString {
            append("Type help for command list\n")
        }
        val welcomeBytes = welcome.toByteArray()
        terminal.feed(welcomeBytes, welcomeBytes.size)

        // 尝试启动 PTY 会话
        initPtySession()
    }

    private fun initPtySession() {
        pipeInput.reset(resetCwd = true)
        val session = ShellExecutor.startTerminalSession(
            context = getApplication(),
            callback = object : ShellExecutor.ExecuteCallback {
                override fun onOutputBytes(bytes: ByteArray) {
                    outputHandler.post { terminal.feed(bytes, bytes.size) }
                }
                override fun onOutput(line: String) {
                    // PTY 输出直接喂入终端模拟器 (已包含 \n, 不额外追加)
                    val bytes = line.toByteArray(Charsets.UTF_8)
                    outputHandler.post { terminal.feed(bytes, bytes.size) }
                }
                override fun onError(error: String) {
                    val bytes = error.toByteArray(Charsets.UTF_8)
                    outputHandler.post { terminal.feed(bytes, bytes.size) }
                }
                override fun onComplete(exitCode: Int) {}
            },
            rows = ptyRowCount,
            cols = ptyColCount,
        )
        if (session != null) {
            ptyMode = true
            ptySupported = true
            usingShizuku = ShellExecutor.shouldUseShizukuTerminal(context)
            val mode = if (usingShizuku) "Shizuku" else "PTY"
            val msg = "[*] $mode terminal mode enabled\n"
            val msgBytes = msg.toByteArray(Charsets.UTF_8)
            terminal.feed(msgBytes, msgBytes.size)
        } else {
            ptyMode = false
            ptySupported = false
            usingShizuku = false
            val msg = "[!] Terminal unavailable\n"
            val msgBytes = msg.toByteArray(Charsets.UTF_8)
            terminal.feed(msgBytes, msgBytes.size)
        }
    }

    /**
     * 确保会话模式与「终端使用 Shizuku」开关一致:
     * 开关或 Shizuku 可用性发生变化时重建会话 (进入终端页时调用)。
     */
    fun ensureSessionUpToDate() {
        val desired = ShellExecutor.shouldUseShizukuTerminal(context)
        if (!ptyMode || desired != usingShizuku) {
            initPtySession()
        }
    }

    // ========== 键盘/命令输入 ==========

    /**
     * 发送键盘输入到 PTY 会话
     * 无论 ptyMode 状态都尝试发送, PTY 断开时自动重连
     */
    fun sendKeyInput(bytes: ByteArray) {
        if (usingShizuku) pipeInput.accept(bytes) else sendRawKeyInput(bytes)
    }

    private fun sendRawKeyInput(bytes: ByteArray) {
        val sent = ShellExecutor.executePtyCommandRaw(bytes)
        // 如果 PTY 会话已断开, 尝试重建
        if (!sent && ptySupported) {
            initPtySession()
            ShellExecutor.executePtyCommandRaw(bytes)
        }
    }

    /**
     * 发送特殊功能键序列到终端
     */
    fun sendSpecialKey(sequence: ByteArray) = sendKeyInput(sequence)

    /**
     * 调整终端尺寸
     */
    fun setTerminalSize(rows: Int, cols: Int) {
        if (rows == ptyRowCount && cols == ptyColCount) return
        ptyRowCount = rows
        ptyColCount = cols
        terminal.resize(rows, cols)
        if (ptyMode) {
            ShellExecutor.setPtyWindowSize(rows, cols)
        }
    }

    /**
     * 清屏 (Ctrl+L)
     */
    fun clearScreen() {
        terminal.clearScreen()
        // 发送 Ctrl+L 到 PTY
        sendSpecialKey(byteArrayOf(0x0C))
    }

    /**
     * 发送 Ctrl+C 中断
     */
    fun sendCtrlC() {
        sendSpecialKey(byteArrayOf(0x03))
    }

    /**
     * 发送 Ctrl+D (EOF)
     */
    fun sendCtrlD() {
        sendSpecialKey(byteArrayOf(0x04))
    }

    /**
     * 发送 Escape
     */
    fun sendEscape() {
        sendSpecialKey(byteArrayOf(0x1B))
    }

    /**
     * 发送 Tab
     */
    fun sendTab() {
        sendSpecialKey(byteArrayOf(0x09))
    }

    /**
     * 复制终端内容到剪贴板
     */
    fun copyOutput() {
        val text = terminal.getAllText()
        ShellExecutor.copyToClipboard(context, text)
    }

    /**
     * 保存终端输出到文件
     */
    fun saveOutput(context: Context): Result<File> {
        return try {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val fileName = "terminal_output_$timestamp.txt"
            // 终端输出存到 Android/data/<包名>/files，外部不可用时回退内部 files
            val outputFile = File(context.getExternalFilesDir(null) ?: context.filesDir, fileName)
            FileWriter(outputFile).use { writer ->
                writer.write(terminal.getAllText())
            }
            Result.success(outputFile)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
