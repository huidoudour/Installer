package dev.huidoudour.installer.util

import android.content.Context
import dev.huidoudour.installer.auth.PrivilegeHelper
import dev.huidoudour.installer.auth.SmartAuthorizer
import dev.huidoudour.installer.auth.SmartAuthorizerCandidate

/**
 * 实验室页面各开关的统一入口（底层委托给 [SmartAuthorizer] 与 [SignaturePrefs]，
 * 保持单一数据源）。
 */
object LabPrefs {

    // ==================== 智能授权 ====================

    /** 是否启用“尝试多个授权器安装” */
    fun isTryMultipleAuthorizersEnabled(context: Context): Boolean =
        SmartAuthorizer.isEnabled(context)

    fun setTryMultipleAuthorizersEnabled(context: Context, enabled: Boolean) {
        SmartAuthorizer.setEnabled(context, enabled)
    }

    /** 是否开启“按安装状态选择授权器”（全新安装→Dhizuku，已安装→所选授权方式） */
    fun isAuthorizerByInstallStateEnabled(context: Context): Boolean =
        SmartAuthorizer.isByInstallStateEnabled(context)

    fun setAuthorizerByInstallStateEnabled(context: Context, enabled: Boolean) {
        SmartAuthorizer.setByInstallStateEnabled(context, enabled)
    }

    /** 智能授权回退候选列表（含启用状态与顺序） */
    fun getCandidates(context: Context): List<SmartAuthorizerCandidate> =
        SmartAuthorizer.getCandidates(context)

    fun setCandidates(context: Context, candidates: List<SmartAuthorizerCandidate>) {
        SmartAuthorizer.setCandidates(context, candidates)
    }

    /** 展示用的当前启用顺序文本，如 `Shizuku->Dhizuku` */
    fun enabledOrderLabel(context: Context): String =
        SmartAuthorizer.enabledOrderLabel(context)

    // ==================== 特权安装开关（Shizuku / Dhizuku 分开） ====================

    /** 是否允许使用 Shizuku 特权安装（关闭后安装不使用 Shizuku） */
    fun isShizukuInstallEnabled(context: Context): Boolean =
        PrivilegeHelper.isShizukuEnabled(context)

    fun setShizukuInstallEnabled(context: Context, enabled: Boolean) {
        PrivilegeHelper.setShizukuEnabled(context, enabled)
    }

    /** 是否允许使用 Dhizuku 特权安装（关闭后安装不使用 Dhizuku） */
    fun isDhizukuInstallEnabled(context: Context): Boolean =
        PrivilegeHelper.isDhizukuEnabled(context)

    fun setDhizukuInstallEnabled(context: Context, enabled: Boolean) {
        PrivilegeHelper.setDhizukuEnabled(context, enabled)
    }

    // ==================== 终端 ====================

    /** 终端是否使用 Shizuku 会话（关闭后回退到 app UID 的 PTY） */
    fun isTerminalShizukuEnabled(context: Context): Boolean =
        PrivilegeHelper.isTerminalShizukuEnabled(context)

    fun setTerminalShizukuEnabled(context: Context, enabled: Boolean) {
        PrivilegeHelper.setTerminalShizukuEnabled(context, enabled)
    }

    // ==================== 兼容性 ====================

    /** 是否使用“Shizuku 非 Shizuku”安装后端（app 自建会话 + shell 批准） */
    fun isShizukuNonAdbEnabled(context: Context): Boolean =
        PrivilegeHelper.isShizukuNonAdbEnabled(context)

    fun setShizukuNonAdbEnabled(context: Context, enabled: Boolean) {
        PrivilegeHelper.setShizukuNonAdbEnabled(context, enabled)
    }

    // ==================== 签名校验 ====================

    /** 是否在安装前校验签名 */
    fun isCheckSignatureEnabled(context: Context): Boolean =
        SignaturePrefs.isCheckEnabled(context)

    fun setCheckSignatureEnabled(context: Context, enabled: Boolean) {
        SignaturePrefs.setCheckEnabled(context, enabled)
    }

    /** 是否显示签名详情 */
    fun isShowSignatureDetailsEnabled(context: Context): Boolean =
        SignaturePrefs.isShowDetailsEnabled(context)

    fun setShowSignatureDetailsEnabled(context: Context, enabled: Boolean) {
        SignaturePrefs.setShowDetailsEnabled(context, enabled)
    }
}
