package dev.huidoudour.installer.auth

import android.content.Context
import android.content.Intent
import android.content.pm.IPackageInstaller
import android.content.pm.IPackageInstallerSession
import android.content.pm.IPackageManager
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.IInterface
import android.os.Process
import android.os.ServiceManager
import android.util.Log
import com.rosan.dhizuku.api.Dhizuku
import dev.huidoudour.installer.R
import dev.huidoudour.installer.install.LocalIntentReceiver
import dev.huidoudour.installer.install.PackageInfoHelper
import dev.huidoudour.installer.install.XapkInstaller
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStreamReader

/**
 * Dhizuku APK 安装辅助类。
 *
 * 主方案使用 [Dhizuku.binderWrapper] 包装 IPackageInstaller Binder，
 * 直接通过 Android PackageInstaller.Session API 安装，无需 shell 命令。
 * 这是 InstallerX-Revived 采用的方式，彻底规避华为设备上 pm 命令的 NPE/SecurityException。
 *
 * 回退方案保留 shell 命令方式，添加 -i 参数指定安装者身份。
 */
object DhizukuInstallHelper {

    interface InstallCallback {
        fun onProgress(message: String)
        fun onSuccess(message: String)
        fun onError(error: String)
    }

    /**
     * 执行 Dhizuku shell 命令（回退方案使用）
     */
    @Throws(Exception::class)
    fun executeCommand(context: Context, command: String): String {
        return try {
            if (!Dhizuku.init(context.applicationContext)) {
                throw Exception(context.getString(R.string.dhizuku_not_initialized))
            }
            val process = Dhizuku.newProcess(arrayOf("sh", "-c", "$command 2>&1"), null, null)
            val output = StringBuilder()
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                output.append(line).append("\n")
            }
            reader.close()
            process.waitFor()
            output.toString().trim()
        } catch (e: Exception) {
            throw Exception(context.getString(R.string.execute_command_failed, e.message), e)
        }
    }

    /**
     * 安装单个 APK。
     * 优先使用 IBinder + PackageInstaller.Session API（同 InstallerX），
     * 失败时回退到 shell 命令方式。
     */
    fun installSingleApk(
        context: Context,
        apkFile: File,
        replaceExisting: Boolean,
        grantPermissions: Boolean,
        allowDowngrade: Boolean = false,
        callback: InstallCallback
    ) {
        Thread {
            try {
                callback.onProgress("Starting APK installation...")

                if (!Dhizuku.init(context.applicationContext)) {
                    val installedPkg = PrivilegeHelper.getInstalledDhizukuPackage(context)
                    if (installedPkg == PrivilegeHelper.DHIZUKU_PACKAGE_CLONE) {
                        throw Exception(context.getString(R.string.dhizuku_clone_service_unavailable, installedPkg))
                    } else {
                        throw Exception(context.getString(R.string.dhizuku_not_initialized))
                    }
                }

                // 同目录存在同名 dex 元数据（.dm）时一并带上，与 Shizuku 单 APK 路径一致
                val dexMetadata = apkFile.absoluteFile.parentFile
                    ?.let { File(it, apkFile.nameWithoutExtension + ".dm") }
                    ?.takeIf { it.isFile }

                // 主方案：通过 IBinder 包装直接使用 PackageInstaller.Session API
                try {
                    installViaPackageInstaller(
                        context, apkFile, dexMetadata, replaceExisting, grantPermissions, allowDowngrade, callback
                    )
                } catch (dmError: Exception) {
                    // 元数据与 APK / ABI / DEX 校验值不兼容时退回不带元数据的会话
                    if (dexMetadata == null) throw dmError
                    callback.onProgress(
                        "Install with dex metadata failed: ${dmError.message}; retrying without it"
                    )
                    installViaPackageInstaller(
                        context, apkFile, null, replaceExisting, grantPermissions, allowDowngrade, callback
                    )
                }
            } catch (binderError: Exception) {
                // 回退方案：shell 命令（带 -i 参数修复华为 NPE）
                Log.w("DhizukuInstallHelper",
                    "Binder approach failed, falling back to shell: ${binderError.message}")
                try {
                    installViaShell(
                        context, apkFile, replaceExisting, grantPermissions, allowDowngrade, callback
                    )
                } catch (shellError: Exception) {
                    callback.onError(context.getString(R.string.install_exception, shellError.message))
                }
            }
        }.start()
    }

    // ==================== IBinder + PackageInstaller.Session 方案 ====================

    /**
     * 通过 Dhizuku.binderWrapper() 包装 IPackageInstaller Binder，
     * 直接使用 Android PackageInstaller.Session API 安装 APK。
     *
     * 设计参考：InstallerX-Revived 的 IBinderAppInstallerRepoImpl
     */
    @Throws(Exception::class)
    private fun installViaPackageInstaller(
        context: Context,
        apkFile: File,
        dexMetadata: File?,
        replaceExisting: Boolean,
        grantPermissions: Boolean,
        allowDowngrade: Boolean,
        callback: InstallCallback
    ) {
        callback.onProgress("Using Dhizuku Binder approach...")

        // 1. 获取 package 服务并包装 Binder
        val packageBinder = ServiceManager.getService("package")
        val wrappedBinder = Dhizuku.binderWrapper(packageBinder)
        val packageManager = IPackageManager.Stub.asInterface(wrappedBinder)

        // 2. 获取 IPackageInstaller
        val iPackageInstaller = IPackageInstaller.Stub.asInterface(
            Dhizuku.binderWrapper(packageManager.packageInstaller.asBinder())
        )

        // 3. 通过反射创建 PackageInstaller 实例（隐藏构造函数）
        val installerPackageName = PrivilegeHelper.getActiveDhizukuPackage(context) ?: PrivilegeHelper.DHIZUKU_PACKAGE
        val userId = Process.myUid() / 100000

        val packageInstaller: PackageInstaller = try {
            // Android 12+ 四参数构造函数
            val ctor = PackageInstaller::class.java.getDeclaredConstructor(
                IPackageInstaller::class.java,
                String::class.java,
                String::class.java,
                Int::class.java
            )
            ctor.isAccessible = true
            ctor.newInstance(iPackageInstaller, installerPackageName, null, userId)
        } catch (_: NoSuchMethodException) {
            // Android 11 三参数构造函数
            val ctor = PackageInstaller::class.java.getDeclaredConstructor(
                IPackageInstaller::class.java,
                String::class.java,
                Int::class.java
            )
            ctor.isAccessible = true
            ctor.newInstance(iPackageInstaller, installerPackageName, userId)
        }

        // 4. 创建 SessionParams
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL
        )

        // 设置安装标志：本次安装需求 + 用户自定义的高级标志
        val flags = InstallFlagOptions.buildSessionFlags(
            context, replaceExisting, grantPermissions, allowDowngrade
        )

        // 通过反射设置 installFlags（隐藏字段）
        val installFlagsField = PackageInstaller.SessionParams::class.java.getDeclaredField("installFlags")
        installFlagsField.isAccessible = true
        installFlagsField.setInt(params, flags)

        // 设置安装者包名（API 34+）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                val setInstallerMethod = PackageInstaller.SessionParams::class.java
                    .getDeclaredMethod("setInstallerPackageName", String::class.java)
                setInstallerMethod.isAccessible = true
                setInstallerMethod.invoke(params, installerPackageName)
            } catch (_: Exception) {
                // 忽略，部分设备可能不支持
            }
        }

        // 设置请求者 UID（originating Uid）
        applyRequesterUid(context, params, callback)

        // 设置 APK 大小（含随会话提交的 dex 元数据）
        params.setSize(apkFile.length() + (dexMetadata?.length() ?: 0L))

        callback.onProgress("Creating install session via Binder...")

        // 5. 创建会话
        val sessionId = packageInstaller.createSession(params)
        callback.onProgress("Session ID: $sessionId")

        // 6. 通过反射替换 session 内的 Binder（关键步骤：确保 session 操作也走 Dhizuku）
        val session = packageInstaller.openSession(sessionId)
        wrapSessionBinder(session)

        // 7. 写入 APK 数据
        callback.onProgress("Writing APK data...")
        session.openWrite("base.apk", 0, apkFile.length()).use { outputStream ->
            FileInputStream(apkFile).use { input ->
                input.copyTo(outputStream)
            }
            session.fsync(outputStream)
        }

        // dex 元数据必须在 APK 之后写入，会话内以 base.dm 与 base.apk 同名配对
        if (dexMetadata != null) {
            callback.onProgress("Writing dex metadata ${dexMetadata.name}...")
            session.openWrite("base.dm", 0, dexMetadata.length()).use { outputStream ->
                FileInputStream(dexMetadata).use { input ->
                    input.copyTo(outputStream)
                }
                session.fsync(outputStream)
            }
        }

        // 8. 提交安装
        callback.onProgress("Submitting install...")
        val receiver = LocalIntentReceiver()
        session.commit(receiver.getIntentSender())

        // 9. 等待并验证结果
        val resultIntent = receiver.getResult()
        val status = resultIntent.getIntExtra(
            PackageInstaller.EXTRA_STATUS,
            PackageInstaller.STATUS_FAILURE
        )

        if (status == PackageInstaller.STATUS_SUCCESS) {
            callback.onSuccess(context.getString(R.string.install_success))
        } else if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // 需要用户确认（如安装未知来源应用），启动确认界面
            @Suppress("DEPRECATION")
            val confirmIntent = resultIntent.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent
            if (confirmIntent != null) {
                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(confirmIntent)
                // 重新等待结果
                val retryIntent = receiver.getResult()
                val retryStatus = retryIntent.getIntExtra(
                    PackageInstaller.EXTRA_STATUS,
                    PackageInstaller.STATUS_FAILURE
                )
                if (retryStatus == PackageInstaller.STATUS_SUCCESS) {
                    callback.onSuccess(context.getString(R.string.install_success))
                } else {
                    val msg = retryIntent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                    callback.onError(context.getString(R.string.install_failed, msg))
                }
            } else {
                val msg = resultIntent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                callback.onError(context.getString(R.string.install_requires_user_action, msg))
            }
        } else {
            val msg = resultIntent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            callback.onError(context.getString(R.string.install_failed_status, status, msg))
        }
    }

    /**
     * 根据用户配置的请求者包名，设置 SessionParams 的 originating UID。
     * 用于权限审计追溯，让系统记录"这个安装是由谁发起的"。
     *
     * 注意：此功能仅在 Dhizuku 路径下生效（使用 PackageInstaller.Session API），
     * Shizuku 的 shell pm 命令不支持 originating UID。
     */
    private fun applyRequesterUid(
        context: Context,
        params: PackageInstaller.SessionParams,
        callback: InstallCallback
    ) {
        val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        val enableCustomRequester = prefs.getBoolean("enable_custom_requester_package", false)

        if (!enableCustomRequester) {
            callback.onProgress("Requester: disabled")
            return
        }

        val requesterPackage = prefs.getString("requester_package", null)?.ifEmpty { null }
        if (requesterPackage.isNullOrEmpty()) {
            callback.onProgress("Requester: no package configured")
            return
        }

        try {
            val uid = context.packageManager.getPackageUid(requesterPackage, 0)
            if (uid < 0) {
                callback.onProgress("Requester: $requesterPackage UID not found (package not installed?)")
                return
            }

            // 方式一：直接设置 originatingUid 字段（public @hide field，比 method 更不容易被隐藏 API 限制拦截）
            try {
                val originatingUidField = PackageInstaller.SessionParams::class.java
                    .getDeclaredField("originatingUid")
                originatingUidField.isAccessible = true
                originatingUidField.setInt(params, uid)
                callback.onProgress("Requester UID set (field): $requesterPackage -> uid=$uid")
                return
            } catch (fieldError: Exception) {
                Log.w("DhizukuInstallHelper",
                    "Field approach failed for originatingUid: ${fieldError.message}, trying method...")
            }

            // 方式二：回退到 setOriginatingUid 方法
            try {
                val setOriginatingUidMethod = PackageInstaller.SessionParams::class.java
                    .getDeclaredMethod("setOriginatingUid", Int::class.javaPrimitiveType!!)
                setOriginatingUidMethod.isAccessible = true
                setOriginatingUidMethod.invoke(params, uid)
                callback.onProgress("Requester UID set (method): $requesterPackage -> uid=$uid")
            } catch (methodError: Exception) {
                callback.onProgress("Requester: setOriginatingUid not available on this device: ${methodError.message}")
            }
        } catch (_: PackageManager.NameNotFoundException) {
            callback.onProgress("Requester: package '$requesterPackage' is not installed on this device")
        } catch (e: Exception) {
            callback.onProgress("Requester: failed to resolve UID for $requesterPackage: ${e.message}")
        }
    }

    /**
     * 通过反射替换 Session 内部的 mSession Binder，
     * 使其操作也经过 Dhizuku 包装（确保 write/commit 等操作拥有设备所有者权限）。
     */
    @Throws(Exception::class)
    private fun wrapSessionBinder(session: PackageInstaller.Session) {
        val sessionClass = session.javaClass
        val mSessionField = sessionClass.getDeclaredField("mSession")
        mSessionField.isAccessible = true
        val originalBinder = (mSessionField.get(session) as? IInterface)?.asBinder()
            ?: return
        val wrappedBinder = Dhizuku.binderWrapper(originalBinder)
        val wrappedSession = IPackageInstallerSession.Stub.asInterface(wrappedBinder)
        mSessionField.set(session, wrappedSession)
    }

    // ==================== Shell 命令回退方案 ====================

    /**
     * Shell 命令回退方案。
     * 优先尝试单命令 pm install（无 pipe 问题），失败后回退到会话模式。
     */
    @Throws(Exception::class)
    private fun installViaShell(
        context: Context,
        apkFile: File,
        replaceExisting: Boolean,
        grantPermissions: Boolean,
        allowDowngrade: Boolean,
        callback: InstallCallback
    ) {
        if (!Dhizuku.init(context.applicationContext)) {
            throw Exception(context.getString(R.string.dhizuku_not_initialized))
        }

        // 方案 2a：单命令 pm install（最可靠，无 pipe 问题）
        try {
            callback.onProgress("Trying single-command install via shell...")
            installWithSingleCommand(context, apkFile, replaceExisting, grantPermissions, allowDowngrade)
            callback.onSuccess(context.getString(R.string.install_success))
            return
        } catch (e: Exception) {
            Log.w("DhizukuInstallHelper",
                "Single-command failed, trying session-based: ${e.message}")
        }

        // 方案 2b：会话模式 pm install-create / install-write / install-commit
        callback.onProgress("Trying session-based install via shell...")
        val apkSize = apkFile.length()

        // 构建 install-create 命令，添加 -S（总大小）和 -i 参数
        val createCmd = StringBuilder("pm install-create")
        createCmd.append(" -S $apkSize")
        createCmd.append(" ").append(InstallFlagOptions.userArgument(context))
        createCmd.append(
            InstallFlagOptions.shellFlags(
                context, replaceExisting, grantPermissions, allowDowngrade
            )
        )
        createCmd.append(" -i ${PrivilegeHelper.getActiveDhizukuPackage(context) ?: PrivilegeHelper.DHIZUKU_PACKAGE}")

        callback.onProgress("Creating install session (shell): $createCmd")
        val createOutput = executeCommand(context, createCmd.toString())

        if (!createOutput.contains("Success")) {
            throw Exception(context.getString(R.string.session_create_failed, createOutput))
        }

        val sessionId = createOutput.substring(
            createOutput.indexOf("[") + 1,
            createOutput.indexOf("]")
        )
        callback.onProgress("Session ID: $sessionId")

        // 写入 APK — 直接通过 pm 进程 stdin（不用 sh -c 避免缓冲问题）
        callback.onProgress("Writing APK data ($apkSize bytes)...")

        try {
            val process = Dhizuku.newProcess(arrayOf("pm", "install-write",
                "-S", apkSize.toString(), sessionId, "base.apk", "-"), null, null)
            val os = process.outputStream
            FileInputStream(apkFile).use { fis ->
                val buffer = ByteArray(65536)
                var bytesRead: Int
                while (fis.read(buffer).also { bytesRead = it } != -1) {
                    os.write(buffer, 0, bytesRead)
                }
            }
            os.flush()
            os.close()

            val writeOutput = process.inputStream.bufferedReader().readText()
            val exitCode = process.waitFor()

            if (exitCode != 0 || !writeOutput.contains("Success")) {
                throw Exception(context.getString(R.string.install_write_failed, "$exitCode: $writeOutput"))
            }
        } catch (e: IOException) {
            // EPIPE 等 IO 异常视为写失败
            throw Exception(context.getString(R.string.install_write_failed, e.message))
        }

        // 提交安装
        callback.onProgress("Submitting install...")
        val commitOutput = executeCommand(context, "pm install-commit $sessionId")

        if (commitOutput.lowercase().contains("success")) {
            callback.onSuccess(context.getString(R.string.install_success))
        } else {
            callback.onError(context.getString(R.string.install_failed, commitOutput))
        }
    }

    /**
     * 单命令 `pm install` 回退方案。
     * 先尝试原始路径，失败后复制到 /data/local/tmp/ 重试。
     * 添加 -i 参数避免华为设备 NPE。
     */
    @Throws(Exception::class)
    private fun installWithSingleCommand(
        context: Context,
        apkFile: File,
        replaceExisting: Boolean,
        grantPermissions: Boolean,
        allowDowngrade: Boolean
    ) {
        fun buildInstallCmd(path: String): String {
            val cmd = StringBuilder("pm install")
            cmd.append(
                InstallFlagOptions.shellFlags(
                    context, replaceExisting, grantPermissions, allowDowngrade
                )
            )
            cmd.append(" -i ${PrivilegeHelper.getActiveDhizukuPackage(context) ?: PrivilegeHelper.DHIZUKU_PACKAGE}")
            cmd.append(" ").append(InstallFlagOptions.userArgument(context))
            cmd.append(" \"$path\"")
            return cmd.toString()
        }

        // 尝试 1：原始文件路径（app 私有目录，Dhizuku shell 可能可读）
        val installOutput = executeCommand(context, buildInstallCmd(apkFile.absolutePath))
        if (installOutput.lowercase().contains("success")) {
            return
        }

        // 尝试 2：复制到 /data/local/tmp/ 后安装
        if (installOutput.contains("Unable to open file") ||
            installOutput.contains("Can't open file") ||
            installOutput.contains("No such file") ||
            installOutput.contains("Permission denied")) {

            val tempName = "install_${System.currentTimeMillis()}.apk"
            val tempPath = "/data/local/tmp/$tempName"

            // cp 无输出或仅含非 error 输出即视为成功；失败时记录日志便于排查
            val copyOutput = executeCommand(context,
                "cp \"${apkFile.absolutePath}\" $tempPath && chmod 644 $tempPath")
            if (copyOutput.lowercase().contains("error")) {
                Log.w("DhizukuInstallHelper", "cp to /data/local/tmp failed: $copyOutput")
            }

            try {
                val retryOutput = executeCommand(context, buildInstallCmd(tempPath))
                if (!retryOutput.lowercase().contains("success")) {
                    throw Exception(context.getString(R.string.install_failed, retryOutput))
                }
            } finally {
                executeCommand(context, "rm -f $tempPath")
            }
        } else {
            throw Exception(context.getString(R.string.install_failed, installOutput))
        }
    }

    // ==================== XAPK 安装 ====================

    /**
     * 安装 XAPK（多个 APK）。
     * 使用 IBinder + PackageInstaller.Session API。
     *
     * 容器内可能打包多个独立应用（包名不同），而一个安装会话只能承载
     * 同一个包的 base + splits，因此先按包名分组，再逐包创建会话安装。
     */
    fun installXapk(
        context: Context,
        xapkPath: String,
        replaceExisting: Boolean,
        grantPermissions: Boolean,
        allowDowngrade: Boolean = false,
        callback: InstallCallback
    ) {
        Thread {
            var extracted: XapkInstaller.ExtractedFiles? = null
            try {
                callback.onProgress("Extracting XAPK...")

                val bundle = XapkInstaller.extractXapk(context, xapkPath)
                extracted = bundle
                val dmSuffix = if (bundle.dexMetadata.isNotEmpty()) {
                    ", ${bundle.dexMetadata.size} dex metadata file(s)"
                } else {
                    ""
                }
                callback.onProgress("Extraction complete, ${bundle.apks.size} APKs found$dmSuffix")

                if (!Dhizuku.init(context.applicationContext)) {
                    throw Exception(context.getString(R.string.dhizuku_not_initialized))
                }

                // 1. 获取 PackageInstaller
                val packageBinder = ServiceManager.getService("package")
                val wrappedBinder = Dhizuku.binderWrapper(packageBinder)
                val packageManager = IPackageManager.Stub.asInterface(wrappedBinder)
                val iPackageInstaller = IPackageInstaller.Stub.asInterface(
                    Dhizuku.binderWrapper(packageManager.packageInstaller.asBinder())
                )

                val installerPackageName = PrivilegeHelper.getActiveDhizukuPackage(context) ?: PrivilegeHelper.DHIZUKU_PACKAGE
                val userId = Process.myUid() / 100000

                val packageInstaller: PackageInstaller = try {
                    val ctor = PackageInstaller::class.java.getDeclaredConstructor(
                        IPackageInstaller::class.java, String::class.java, String::class.java, Int::class.java
                    )
                    ctor.isAccessible = true
                    ctor.newInstance(iPackageInstaller, installerPackageName, null, userId)
                } catch (_: NoSuchMethodException) {
                    val ctor = PackageInstaller::class.java.getDeclaredConstructor(
                        IPackageInstaller::class.java, String::class.java, Int::class.java
                    )
                    ctor.isAccessible = true
                    ctor.newInstance(iPackageInstaller, installerPackageName, userId)
                }

                // 2. 按包名分组：一个容器可能包含多个独立应用
                val groups = PackageInfoHelper.groupByPackageName(context, bundle.apks)
                if (groups.size > 1) {
                    callback.onProgress("Container contains ${groups.size} packages, installing one by one...")
                }

                // 3. 逐包安装
                var groupIndex = 0
                for ((packageName, apks) in groups) {
                    groupIndex++
                    // 与 APK 同名的 dex 元数据（baselineProfile/<层级>/<apk>.dm）
                    val dexMetadata = bundle.firstDexMetadataFor(apks)
                    if (dexMetadata != null) {
                        callback.onProgress("Dex metadata matched: ${dexMetadata.name}")
                    }
                    try {
                        try {
                            installPackageGroup(
                                context, packageInstaller, installerPackageName,
                                apks, dexMetadata, groupIndex, groups.size,
                                replaceExisting, grantPermissions, allowDowngrade, callback
                            )
                        } catch (groupError: Exception) {
                            // 元数据与 APK / ABI / DEX 校验值不兼容时退回不带元数据的会话
                            if (dexMetadata == null) throw groupError
                            callback.onProgress(
                                "Install with dex metadata failed: ${groupError.message}; retrying without it"
                            )
                            installPackageGroup(
                                context, packageInstaller, installerPackageName,
                                apks, null, groupIndex, groups.size,
                                replaceExisting, grantPermissions, allowDowngrade, callback
                            )
                        }
                    } catch (e: Exception) {
                        throw Exception("[$groupIndex/${groups.size}] $packageName: ${e.message}", e)
                    }
                }

                callback.onSuccess(
                    context.getString(R.string.xapk_install_success_msg, bundle.apks.size)
                )

            } catch (e: Exception) {
                callback.onError(context.getString(R.string.xapk_install_exception, e.message))
            } finally {
                extracted?.let { XapkInstaller.cleanupTempFiles(it.all) }
            }
        }.start()
    }

    /**
     * 为一个包（base + splits）创建并提交安装会话。
     *
     * 必须逐包调用：多个基准 APK 写入同一个会话会被系统拒绝
     * （INSTALL_FAILED_INVALID_APK: Split null was defined multiple times）。
     */
    @Throws(Exception::class)
    private fun installPackageGroup(
        context: Context,
        packageInstaller: PackageInstaller,
        installerPackageName: String,
        apks: List<File>,
        dexMetadata: File?,
        groupIndex: Int,
        groupCount: Int,
        replaceExisting: Boolean,
        grantPermissions: Boolean,
        allowDowngrade: Boolean,
        callback: InstallCallback
    ) {
        val label = if (groupCount > 1) "($groupIndex/$groupCount) " else ""

        // 包含基准 APK（单 APK 或 base+split）时必须使用 FULL_INSTALL，
        // 只有纯 split 集合（不含基准 APK）才使用 INHERIT_EXISTING
        val hasBaseApk = PackageInfoHelper.containsBaseApk(context, apks)
        val params = PackageInstaller.SessionParams(
            if (hasBaseApk)
                PackageInstaller.SessionParams.MODE_FULL_INSTALL
            else
                PackageInstaller.SessionParams.MODE_INHERIT_EXISTING
        )
        callback.onProgress("${label}Install mode: ${if (hasBaseApk) "FULL_INSTALL" else "INHERIT_EXISTING"}")

        val flags = InstallFlagOptions.buildSessionFlags(
            context, replaceExisting, grantPermissions, allowDowngrade
        )
        val installFlagsField = PackageInstaller.SessionParams::class.java.getDeclaredField("installFlags")
        installFlagsField.isAccessible = true
        installFlagsField.setInt(params, flags)

        params.setSize(apks.sumOf { it.length() } + (dexMetadata?.length() ?: 0L))

        // 设置安装者包名（API 34+）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                val setInstallerMethod = PackageInstaller.SessionParams::class.java
                    .getDeclaredMethod("setInstallerPackageName", String::class.java)
                setInstallerMethod.isAccessible = true
                setInstallerMethod.invoke(params, installerPackageName)
            } catch (_: Exception) {
                // 忽略，部分设备可能不支持
            }
        }

        // 设置请求者 UID（originating Uid）
        applyRequesterUid(context, params, callback)

        callback.onProgress("${label}Creating install session via Binder...")
        val sessionId = packageInstaller.createSession(params)
        callback.onProgress("${label}Session ID: $sessionId")

        val session = packageInstaller.openSession(sessionId)
        wrapSessionBinder(session)

        try {
            // 写入该包的全部 APK
            for ((index, apkFile) in apks.withIndex()) {
                callback.onProgress("${label}[${index + 1}/${apks.size}] ${apkFile.name}")
                session.openWrite(apkFile.name, 0, apkFile.length()).use { outputStream ->
                    FileInputStream(apkFile).use { input ->
                        input.copyTo(outputStream)
                    }
                    session.fsync(outputStream)
                }
            }

            // dex 元数据必须在 APK 之后写入，系统按同名文件配对 ART 元数据
            if (dexMetadata != null) {
                callback.onProgress("${label}Writing dex metadata ${dexMetadata.name}...")
                session.openWrite(dexMetadata.name, 0, dexMetadata.length()).use { outputStream ->
                    FileInputStream(dexMetadata).use { input ->
                        input.copyTo(outputStream)
                    }
                    session.fsync(outputStream)
                }
            }

            // 提交
            callback.onProgress("${label}Submitting install...")
            val receiver = LocalIntentReceiver()
            session.commit(receiver.getIntentSender())

            var resultIntent = receiver.getResult()
            var status = resultIntent.getIntExtra(
                PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE
            )

            // 需要用户确认（如安装未知来源应用），启动确认界面后重新等待结果
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                @Suppress("DEPRECATION")
                val confirmIntent = resultIntent.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(confirmIntent)
                    resultIntent = receiver.getResult()
                    status = resultIntent.getIntExtra(
                        PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE
                    )
                }
            }

            if (status != PackageInstaller.STATUS_SUCCESS) {
                val msg = resultIntent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                throw Exception(context.getString(R.string.install_failed_status, status, msg))
            }
        } finally {
            runCatching { session.close() }
        }
    }
}
