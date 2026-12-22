package dev.huidoudour.installer.ui.lab

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.huidoudour.installer.auth.Authorizer
import dev.huidoudour.installer.auth.InstallFlagOptions
import dev.huidoudour.installer.auth.SmartAuthorizer
import dev.huidoudour.installer.auth.SmartAuthorizerCandidate
import dev.huidoudour.installer.util.LabPrefs
import dev.huidoudour.installer.util.LogManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 实验室页面 ViewModel：管理智能授权与签名校验相关开关及回退列表。
 */
class LabViewModel(application: Application) : AndroidViewModel(application) {

    private val context get() = getApplication<Application>()

    private val _tryMultipleAuthorizers = MutableStateFlow(
        LabPrefs.isTryMultipleAuthorizersEnabled(context)
    )
    val tryMultipleAuthorizers: StateFlow<Boolean> = _tryMultipleAuthorizers.asStateFlow()

    private val _authorizerByInstallState = MutableStateFlow(
        LabPrefs.isAuthorizerByInstallStateEnabled(context)
    )
    val authorizerByInstallState: StateFlow<Boolean> = _authorizerByInstallState.asStateFlow()

    // 全局开关（分开）：是否使用 Shizuku / Dhizuku 特权安装（关闭后该项安装一律走系统安装器）
    private val _useShizuku = MutableStateFlow(LabPrefs.isShizukuInstallEnabled(context))
    val useShizuku: StateFlow<Boolean> = _useShizuku.asStateFlow()

    private val _useDhizuku = MutableStateFlow(LabPrefs.isDhizukuInstallEnabled(context))
    val useDhizuku: StateFlow<Boolean> = _useDhizuku.asStateFlow()

    // 终端是否使用 Shizuku 会话（关闭后终端回退到 app UID 的 PTY）
    private val _useShizukuTerminal = MutableStateFlow(LabPrefs.isTerminalShizukuEnabled(context))
    val useShizukuTerminal: StateFlow<Boolean> = _useShizukuTerminal.asStateFlow()

    // 兼容性：是否使用“Shizuku 非 Shizuku”安装后端（绕过 ROM 的 shell 安装确认）
    private val _useShizukuNonAdb = MutableStateFlow(LabPrefs.isShizukuNonAdbEnabled(context))
    val useShizukuNonAdb: StateFlow<Boolean> = _useShizukuNonAdb.asStateFlow()

    private val _candidates = MutableStateFlow(LabPrefs.getCandidates(context))
    val candidates: StateFlow<List<SmartAuthorizerCandidate>> = _candidates.asStateFlow()

    private val _checkSignature = MutableStateFlow(LabPrefs.isCheckSignatureEnabled(context))
    val checkSignature: StateFlow<Boolean> = _checkSignature.asStateFlow()

    private val _showSignatureDetails = MutableStateFlow(
        LabPrefs.isShowSignatureDetailsEnabled(context)
    )
    val showSignatureDetails: StateFlow<Boolean> = _showSignatureDetails.asStateFlow()

    private val _availability = MutableStateFlow<Map<Authorizer, Boolean>>(emptyMap())
    val availability: StateFlow<Map<Authorizer, Boolean>> = _availability.asStateFlow()

    // 高级安装标志（按标志名记录），与安装 helper 共用同一份持久化配置。
    private val _customInstallFlags = MutableStateFlow(InstallFlagOptions.enabledFlags(context))
    val customInstallFlags: StateFlow<Set<InstallFlagOptions.Flag>> =
        _customInstallFlags.asStateFlow()

    init {
        refreshAvailability()
    }

    /** 重新检测各授权方式当前是否可用（已安装且已授权 / 系统安装器） */
    fun refreshAvailability() {
        viewModelScope.launch(Dispatchers.IO) {
            val map = Authorizer.entries.associateWith { SmartAuthorizer.isAvailable(context, it) }
            withContext(Dispatchers.Main) { _availability.value = map }
        }
    }

    fun setTryMultipleAuthorizers(enabled: Boolean) {
        _tryMultipleAuthorizers.value = enabled
        LabPrefs.setTryMultipleAuthorizersEnabled(context, enabled)
    }

    fun setAuthorizerByInstallState(enabled: Boolean) {
        _authorizerByInstallState.value = enabled
        LabPrefs.setAuthorizerByInstallStateEnabled(context, enabled)
        // 与“Shizuku 非 Shizuku”互斥：开启本项时强制关闭非 ADB 后端
        if (enabled) setUseShizukuNonAdb(false)
    }

    /** 开启/关闭 Shizuku 特权安装开关（关闭后安装不使用 Shizuku） */
    fun setUseShizuku(enabled: Boolean) {
        _useShizuku.value = enabled
        LabPrefs.setShizukuInstallEnabled(context, enabled)
    }

    /** 开启/关闭 Dhizuku 特权安装开关（关闭后安装不使用 Dhizuku） */
    fun setUseDhizuku(enabled: Boolean) {
        _useDhizuku.value = enabled
        LabPrefs.setDhizukuInstallEnabled(context, enabled)
    }

    /** 开启/关闭终端使用 Shizuku（关闭后终端回退到 app UID 的 PTY） */
    fun setUseShizukuTerminal(enabled: Boolean) {
        _useShizukuTerminal.value = enabled
        LabPrefs.setTerminalShizukuEnabled(context, enabled)
    }

    /** 开启/关闭“Shizuku 非 Shizuku”安装后端 */
    fun setUseShizukuNonAdb(enabled: Boolean) {
        _useShizukuNonAdb.value = enabled
        LabPrefs.setShizukuNonAdbEnabled(context, enabled)
        // 与“按安装状态选择授权方式”互斥：开启本项时强制关闭安装状态分派
        if (enabled) setAuthorizerByInstallState(false)
    }

    fun setCheckSignature(enabled: Boolean) {
        _checkSignature.value = enabled
        LabPrefs.setCheckSignatureEnabled(context, enabled)
    }

    fun setShowSignatureDetails(enabled: Boolean) {
        _showSignatureDetails.value = enabled
        LabPrefs.setShowSignatureDetailsEnabled(context, enabled)
    }

    /** 切换单个高级安装标志，立即持久化并输出到日志页。 */
    fun setInstallFlag(flag: InstallFlagOptions.Flag, enabled: Boolean) {
        InstallFlagOptions.setFlag(context, flag, enabled)
        _customInstallFlags.value = InstallFlagOptions.enabledFlags(context)
        LogManager.getInstance().addLog(
            "Custom install flag ${flag.name} ${if (enabled) "enabled" else "disabled"}",
            "Settings"
        )
    }

    /** 清空全部高级安装标志。 */
    fun clearInstallFlags() {
        InstallFlagOptions.clearFlags(context)
        _customInstallFlags.value = emptySet()
        LogManager.getInstance().addLog("All custom install flags cleared", "Settings")
    }

    /**
     * 更新回退候选列表（勾选 / 排序）。
     * @return false 表示被拒绝（至少需保留 1 个启用）
     */
    fun updateCandidates(newCandidates: List<SmartAuthorizerCandidate>): Boolean {
        if (newCandidates.none { it.enabled }) return false
        _candidates.value = newCandidates
        LabPrefs.setCandidates(context, newCandidates)
        return true
    }

    /** 展示用的当前启用顺序文本 */
    fun enabledOrderLabel(): String = LabPrefs.enabledOrderLabel(context)
}
