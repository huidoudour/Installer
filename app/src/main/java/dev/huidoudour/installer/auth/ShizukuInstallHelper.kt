package dev.huidoudour.installer.auth

import android.content.Context
import android.content.pm.IPackageInstaller
import android.content.pm.IPackageInstallerSession
import android.content.pm.IPackageManager
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.IInterface
import android.os.ServiceManager
import android.util.Log
import dev.huidoudour.installer.R
import dev.huidoudour.installer.install.LocalIntentReceiver
import dev.huidoudour.installer.install.PackageInfoHelper
import dev.huidoudour.installer.install.XapkInstaller
import rikka.shizuku.ShizukuBinderWrapper
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader

/**
 * Shizuku APK 安装辅助类。
 *
 * 主方案使用 [ShizukuBinderWrapper] 包装 IPackageInstaller Binder，
 * 直接通过 Android PackageInstaller.Session API 安装（与 InstallerX 一致）。
 * 这样可以支持 setOriginatingUid（请求者参数）。
 *
 * 回退方案保留 shell pm 命令方式（无 originating UID 支持）。
 */
object ShizukuInstallHelper {

    interface InstallCallback {
        fun onProgress(message: String)
        fun onSuccess(message: String)
        fun onError(error: String)
    }

    // ==================== Shell 命令方法（回退方案 + 其他用途） ====================

    /**
     * 执行 Shizuku 命令
     */
    @Throws(Exception::class)
    fun executeCommand(context: Context, command: String): String {
        return try {
            val shizukuClass = Class.forName("rikka.shizuku.Shizuku")
            val newProcessMethod = shizukuClass.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            newProcessMethod.isAccessible = true

            val process = newProcessMethod.invoke(
                null,
                arrayOf("sh", "-c", command),
                null,
                null
            ) as Process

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
     * 执行 Shizuku 命令并传入文件数据
     */
    @Throws(Exception::class)
    fun executeCommandWithInput(context: Context, command: String, inputFile: File): String {
        return try {
            val shizukuClass = Class.forName("rikka.shizuku.Shizuku")
            val newProcessMethod = shizukuClass.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            newProcessMethod.isAccessible = true

            val process = newProcessMethod.invoke(
                null,
                arrayOf("sh", "-c", command),
                null,
                null
            ) as Process

            val fis = FileInputStream(inputFile)
            val os = process.outputStream
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (fis.read(buffer).also { bytesRead = it } != -1) {
                os.write(buffer, 0, bytesRead)
            }
            os.flush()
            os.close()
            fis.close()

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

    // ==================== Binder-based Session API（主方案） ====================

    /**
     * 安装单个 APK。
     * 优先使用 ShizukuBinderWrapper + PackageInstaller.Session API，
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
                callback.onProgress("Starting APK installation (Shizuku Binder)...")

                // 主方案：通过 ShizukuBinderWrapper + PackageInstaller.Session API
                // 单独安装的 APK 若同目录存在同名 dex 元数据（.dm），也一并带上
                installViaPackageInstaller(
                    context, singleApkBundle(apkFile), allowDowngrade, callback
                )
                callback.onSuccess(context.getString(R.string.install_success))
            } catch (binderError: Exception) {
                Log.w("ShizukuInstallHelper",
                    "Binder approach failed, falling back to shell: ${binderError.message}")
                try {
                    installSingleApkViaShell(
                        context, apkFile, replaceExisting, grantPermissions, allowDowngrade, callback
                    )
                } catch (shellError: Exception) {
                    callback.onError(context.getString(R.string.install_exception, shellError.message))
                }
            }
        }.start()
    }

    /** 单 APK 安装：把同目录下同名的 dex 元数据（`.dm`）作为伴随文件附上。 */
    private fun singleApkBundle(apkFile: File): XapkInstaller.ExtractedFiles {
        val parent = apkFile.absoluteFile.parentFile
        val dexMetadata = parent
            ?.let { File(it, apkFile.nameWithoutExtension + ".dm") }
            ?.takeIf { it.isFile }
        return XapkInstaller.ExtractedFiles(
            apks = listOf(apkFile),
            dexMetadata = listOfNotNull(dexMetadata)
        )
    }

    /**
     * 安装 XAPK (多个 APK)。
     * 优先使用 ShizukuBinderWrapper + PackageInstaller.Session API。
     *
     * 容器内若带有与 APK 同名的 dex 元数据（`.dm`），会作为 ART 元数据
     * 一并写入同一个安装会话；元数据不被系统接受时自动去掉再重试一次。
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

                // 主方案：通过 ShizukuBinderWrapper + PackageInstaller.Session API
                installViaPackageInstaller(context, bundle, allowDowngrade, callback)
                callback.onSuccess(
                    context.getString(R.string.xapk_install_success_msg, bundle.apks.size)
                )
            } catch (binderError: Exception) {
                Log.w("ShizukuInstallHelper",
                    "Binder approach failed, falling back to shell: ${binderError.message}")
                try {
                    installXapkViaShell(
                        context, xapkPath, replaceExisting, grantPermissions, allowDowngrade, callback
                    )
                } catch (shellError: Exception) {
                    callback.onError(context.getString(R.string.xapk_install_exception, shellError.message))
                }
            } finally {
                extracted?.let { XapkInstaller.cleanupTempFiles(it.all) }
            }
        }.start()
    }

    // ==================== Binder-based PackageInstaller.Session 实现 ====================

    /**
     * 使用 PackageInstaller.Session API 安装 APK，支持两种后端：
     * - 常规：ShizukuBinderWrapper 包装 IPackageInstaller，整个会话以 shell UID 运行；
     * - 非 ADB（实验性）：仅用于首次安装，会话由应用自身 UID 创建，
     *   仅批准挂起会话时借用 Shizuku 权限；覆盖安装继续走常规后端。
     *
     * 设计参考：InstallerX-Revived 的 ShizukuAppInstallerRepoImpl / IBinderAppInstallerRepoImpl，
     * 以及 ShizukuNonAdbAppInstallerRepoImpl。
     */
    @Throws(Exception::class)
    private fun installViaPackageInstaller(
        context: Context,
        extracted: XapkInstaller.ExtractedFiles,
        allowDowngrade: Boolean,
        callback: InstallCallback
    ) {
        // 非 ADB 后端只用于首次安装：会话由本应用自建（安装者固定为本应用、
        // 请求者只能是自身 UID），覆盖安装继续走 shell 会话，
        // 避免吞掉用户自定义的请求者/执行者参数。
        val nonAdbEnabled = PrivilegeHelper.isShizukuNonAdbEnabled(context)

        // 跨用户安装（指定用户≠当前用户、目标为「所有用户」或启用「为所有用户安装」标志）
        // 需要 shell 权限，应用自建会话会被系统拒绝，此时跳过非 ADB 后端改走 shell 会话
        val customUserId = InstallUserOptions.customTargetUserId(context)
        val crossUserRequested =
            (customUserId != null && customUserId != InstallUserOptions.currentUserId()) ||
                InstallFlagOptions.Flag.AllUsers in InstallFlagOptions.enabledFlags(context)

        // 2. 按包名分组：一个容器可能打包多个独立应用，
        // 同一个安装会话只能承载同一个包的 base + splits
        val groups = PackageInfoHelper.groupByPackageName(context, extracted.apks)
        if (groups.size > 1) {
            callback.onProgress("Container contains ${groups.size} packages, installing one by one...")
        }

        // 常规后端需要 shell 权限的 PackageInstaller；全部为首次安装时无需创建
        val regularInstallerProvider = { getPackageInstaller(context) }

        // 3. 逐包安装
        var groupIndex = 0
        for ((packageName, apks) in groups) {
            groupIndex++
            // 仅首次安装走非 ADB 后端；已安装（含系统预装）的覆盖安装
            // 与跨用户安装保留用户自定义参数 / 目标用户，继续使用 shell 会话
            val installed = PackageInfoHelper.isAppInstalled(context, packageName)
            val useNonAdbBackend = nonAdbEnabled && !installed && !crossUserRequested
            if (nonAdbEnabled && !installed && crossUserRequested) {
                callback.onProgress(
                    "Non-ADB backend skipped for $packageName: cross-user install requires the shell session backend"
                )
            }
            callback.onProgress(
                if (useNonAdbBackend) "Using app-owned non-ADB install session (first install)..."
                else "Using Shizuku Binder approach..."
            )

            // 与 APK 同名的 dex 元数据（容器里常见的 baselineProfile/<层级>/<apk>.dm）
            val dexMetadata = extracted.firstDexMetadataFor(apks)
            if (dexMetadata != null) {
                callback.onProgress("Dex metadata matched: ${dexMetadata.name}")
            }

            try {
                try {
                    installGroup(
                        context, useNonAdbBackend, regularInstallerProvider, apks, dexMetadata,
                        groupIndex, groups.size, allowDowngrade, callback
                    )
                } catch (groupError: Exception) {
                    // dex 元数据与当前 APK / ABI / DEX 校验值不兼容时，
                    // 系统可能拒绝整个会话，此时退回不带元数据的安装
                    if (dexMetadata == null) throw groupError
                    callback.onProgress(
                        "Install with dex metadata failed: ${groupError.message}; retrying without it"
                    )
                    installGroup(
                        context, useNonAdbBackend, regularInstallerProvider, apks, null,
                        groupIndex, groups.size, allowDowngrade, callback
                    )
                }
            } catch (e: Exception) {
                throw Exception("[$groupIndex/${groups.size}] $packageName: ${e.message}", e)
            }
        }
    }

    /**
     * 按选定的后端安装单个包（base + splits，可选附带 dex 元数据）。
     */
    @Throws(Exception::class)
    private fun installGroup(
        context: Context,
        useNonAdbBackend: Boolean,
        regularInstallerProvider: () -> PackageInstaller,
        apks: List<File>,
        dexMetadata: File?,
        groupIndex: Int,
        groupCount: Int,
        allowDowngrade: Boolean,
        callback: InstallCallback
    ) {
        if (useNonAdbBackend) {
            installPackageGroupNonAdb(
                context, apks, dexMetadata, groupIndex, groupCount, allowDowngrade, callback
            )
        } else {
            installPackageGroup(
                context, regularInstallerProvider(), apks, dexMetadata,
                groupIndex, groupCount, allowDowngrade, callback
            )
        }
    }

    /**
     * 非 ADB 后端：安装会话由本应用自身 UID 创建与写入，仅在系统挂起会话时
     * 借 Shizuku 的 shell 权限代为批准。
     *
     * shell 创建的会话会被 PackageInstallerService 打上 INSTALL_FROM_ADB，
     * 部分 ROM 因此弹出 shell 安装确认框；应用自建会话不带该标记，
     * 可在不弹窗的前提下完成安装。
     *
     * 设计参考：InstallerX-Revived 的 ShizukuNonAdbAppInstallerRepoImpl（safe mode）。
     */
    @Throws(Exception::class)
    private fun installPackageGroupNonAdb(
        context: Context,
        apkFiles: List<File>,
        dexMetadata: File?,
        groupIndex: Int,
        groupCount: Int,
        allowDowngrade: Boolean,
        callback: InstallCallback
    ) {
        val label = if (groupCount > 1) "($groupIndex/$groupCount) " else ""

        val hasBaseApk = PackageInfoHelper.containsBaseApk(context, apkFiles)
        val params = if (hasBaseApk) {
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        } else {
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_INHERIT_EXISTING)
        }
        callback.onProgress("${label}Install mode: ${if (hasBaseApk) "FULL_INSTALL" else "INHERIT_EXISTING"}")

        // 设置安装标志：覆盖安装 + 用户自定义的高级标志
        var flags = InstallFlagOptions.buildSessionFlags(
            context,
            replaceExisting = true,
            grantPermissions = false,
            allowDowngrade = allowDowngrade
        )
        // 自建会话不能携带 ADB 来源标记与“授权全部运行时权限”（后者需要 shell 能力），
        // 否则系统会重新按 ADB/shell 来源处理会话。
        flags = flags and InstallFlagOptions.INSTALL_FROM_ADB.inv()
        flags = flags and InstallFlagOptions.INSTALL_GRANT_ALL_REQUESTED_PERMISSIONS.inv()
        val installFlagsField = PackageInstaller.SessionParams::class.java.getDeclaredField("installFlags")
        installFlagsField.isAccessible = true
        installFlagsField.setInt(params, flags)

        // 安装者包名无需设置：PackageInstaller 会自动使用应用自身包名。
        // 请求者 UID 同理只能声明自身 UID，其他应用的 UID 需要
        // PACKAGE_VERIFICATION_AGENT，系统会直接拒绝整个会话。
        applyRequesterUid(context, params, callback, restrictToSelf = true)

        // 设置 APK 大小（含随会话提交的 dex 元数据）
        val totalSize = apkFiles.sumOf { it.length() } + (dexMetadata?.length() ?: 0L)
        params.setSize(totalSize)

        // Android 14+ 可为指定 UID 关闭安装校验（必须在下发 createSession 之前）。
        // 这是自建会话跳过 Play 保护 / 厂商校验弹窗的关键，调用需要 shell 权限。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                getPrivilegedPackageInstaller()
                    .disableVerificationForUid(android.os.Process.myUid())
            }.onFailure {
                callback.onProgress("${label}Verification bypass unavailable: ${it.message}")
            }
        }

        callback.onProgress("${label}Creating app-owned install session...")
        val packageInstaller = context.packageManager.packageInstaller
        val sessionId = packageInstaller.createSession(params)
        callback.onProgress("${label}Session ID: $sessionId")

        // 关键差异：不包装 session Binder，open/write/commit 全部保持在应用自身 UID 下
        val session = packageInstaller.openSession(sessionId)
        try {
            for ((index, apkFile) in apkFiles.withIndex()) {
                val name = apkFile.name
                callback.onProgress("${label}[${index + 1}/${apkFiles.size}] Writing $name...")
                session.openWrite(name, 0, apkFile.length()).use { outputStream ->
                    FileInputStream(apkFile).use { input ->
                        input.copyTo(outputStream)
                    }
                    session.fsync(outputStream)
                }
            }

            // 自建会话同样按文件名配对 ART 元数据，系统识别后可直接省掉一次 dex2oat
            if (dexMetadata != null) {
                writeDexMetadata(session, dexMetadata, label, callback)
            }

            callback.onProgress("${label}Submitting install...")
            val receiver = LocalIntentReceiver()
            session.commit(receiver.getIntentSender())

            var resultIntent = receiver.getResult()
            var status = resultIntent.getIntExtra(
                PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE
            )

            // 系统把会话挂起等待“用户确认”时，用 shell 权限替用户批准，保持静默安装
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                callback.onProgress("${label}Approving pending session via Shizuku...")
                val privilegedInstaller = getPrivilegedPackageInstaller()
                try {
                    privilegedInstaller.setPermissionsResult(sessionId, true)
                } catch (approveError: Exception) {
                    runCatching { privilegedInstaller.abandonSession(sessionId) }
                    throw approveError
                }
                resultIntent = receiver.getResult()
                status = resultIntent.getIntExtra(
                    PackageInstaller.EXTRA_STATUS,
                    PackageInstaller.STATUS_FAILURE
                )
            }

            if (status != PackageInstaller.STATUS_SUCCESS) {
                val msg = resultIntent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                throw Exception(context.getString(R.string.install_failed_status, status, msg))
            }
        } finally {
            runCatching { session.close() }
        }
    }

    /**
     * 通过 Shizuku 的 shell 权限获取 IPackageInstaller。
     * 仅用于批准挂起会话 / 关闭安装校验两类特权操作，
     * 会话的创建与写入仍保持在应用自身 UID 下。
     */
    @Throws(Exception::class)
    private fun getPrivilegedPackageInstaller(): IPackageInstaller {
        val packageBinder = ServiceManager.getService("package")
        val packageManager = IPackageManager.Stub.asInterface(ShizukuBinderWrapper(packageBinder))
        return IPackageInstaller.Stub.asInterface(
            ShizukuBinderWrapper(packageManager.packageInstaller.asBinder())
        )
    }

    /**
     * 为单个包（base + splits）创建并提交安装会话。
     *
     * 必须逐包调用：多个基准 APK 写入同一个会话会被系统拒绝
     * （INSTALL_FAILED_INVALID_APK: Split null was defined multiple times）。
     */
    @Throws(Exception::class)
    private fun installPackageGroup(
        context: Context,
        packageInstaller: PackageInstaller,
        apkFiles: List<File>,
        dexMetadata: File?,
        groupIndex: Int,
        groupCount: Int,
        allowDowngrade: Boolean,
        callback: InstallCallback
    ) {
        val label = if (groupCount > 1) "($groupIndex/$groupCount) " else ""

        // 包含基准 APK（单 APK 或 base+split）时必须使用 FULL_INSTALL，
        // 只有纯 split 集合（不含基准 APK）才使用 INHERIT_EXISTING
        val hasBaseApk = PackageInfoHelper.containsBaseApk(context, apkFiles)
        val params = if (hasBaseApk) {
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        } else {
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_INHERIT_EXISTING)
        }
        callback.onProgress("${label}Install mode: ${if (hasBaseApk) "FULL_INSTALL" else "INHERIT_EXISTING"}")

        // 设置安装标志：覆盖安装 + 用户自定义的高级标志
        var flags = InstallFlagOptions.buildSessionFlags(
            context,
            replaceExisting = true,
            grantPermissions = false,
            allowDowngrade = allowDowngrade
        )
        // 目标用户与「为所有用户安装」的关系：会话绑定具体 userId 时不能声明 ALL_USERS；
        // 目标为「所有用户」时显式声明 INSTALL_ALL_USERS（会话仍属于当前用户）
        when (InstallUserOptions.customTargetUserId(context)) {
            InstallUserOptions.ALL_USERS_ID -> flags = flags or InstallFlagOptions.INSTALL_ALL_USERS
            null -> Unit
            else -> flags = flags and InstallFlagOptions.INSTALL_ALL_USERS.inv()
        }
        val installFlagsField = PackageInstaller.SessionParams::class.java.getDeclaredField("installFlags")
        installFlagsField.isAccessible = true
        installFlagsField.setInt(params, flags)

        // 设置安装者包名
        val installerPackage = getInstallerPackage(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && installerPackage.isNotEmpty()) {
            try {
                val setInstallerMethod = PackageInstaller.SessionParams::class.java
                    .getDeclaredMethod("setInstallerPackageName", String::class.java)
                setInstallerMethod.isAccessible = true
                setInstallerMethod.invoke(params, installerPackage)
                callback.onProgress("installer: $installerPackage")
            } catch (_: Exception) {}
        }

        // 设置请求者 UID（originating Uid）—— 与 InstallerX 一致
        applyRequesterUid(context, params, callback)

        // 设置 APK 大小（含随会话提交的 dex 元数据）
        val totalSize = apkFiles.sumOf { it.length() } + (dexMetadata?.length() ?: 0L)
        params.setSize(totalSize)

        callback.onProgress("${label}Creating install session via Shizuku Binder...")

        // 创建会话
        val sessionId = packageInstaller.createSession(params)
        callback.onProgress("${label}Session ID: $sessionId")

        // 打开会话并包装 session 内部 Binder（关键！否则 write/commit 会因权限不足失败）
        val session = packageInstaller.openSession(sessionId)
        wrapSessionBinder(session)

        try {
            // 写入 APK 数据
            for ((index, apkFile) in apkFiles.withIndex()) {
                val name = apkFile.name
                callback.onProgress("${label}[${index + 1}/${apkFiles.size}] Writing $name...")
                session.openWrite(name, 0, apkFile.length()).use { outputStream ->
                    FileInputStream(apkFile).use { input ->
                        input.copyTo(outputStream)
                    }
                    session.fsync(outputStream)
                }
            }

            // dex 元数据必须在 APK 之后写入：系统按同名文件配对 ART 元数据
            if (dexMetadata != null) {
                writeDexMetadata(session, dexMetadata, label, callback)
            }

            // 提交安装
            callback.onProgress("${label}Submitting install...")
            val receiver = LocalIntentReceiver()
            session.commit(receiver.getIntentSender())

            val resultIntent = receiver.getResult()
            val status = resultIntent.getIntExtra(
                PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE
            )

            if (status != PackageInstaller.STATUS_SUCCESS) {
                val msg = resultIntent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                throw Exception(context.getString(R.string.install_failed_status, status, msg))
            }
        } finally {
            runCatching { session.close() }
        }
    }

    /**
     * 把 dex 元数据（`.dm`）写入安装会话。
     *
     * 文件名必须与同会话中 APK 的名字配对（`base.apk` ↔ `base.dm`），
     * 系统在提交时才会把它当作 ART 元数据而不是普通文件。
     */
    private fun writeDexMetadata(
        session: PackageInstaller.Session,
        dexMetadata: File,
        label: String,
        callback: InstallCallback
    ) {
        callback.onProgress("${label}Writing dex metadata ${dexMetadata.name}...")
        session.openWrite(dexMetadata.name, 0, dexMetadata.length()).use { outputStream ->
            FileInputStream(dexMetadata).use { input ->
                input.copyTo(outputStream)
            }
            session.fsync(outputStream)
        }
    }

    /**
     * 获取通过 ShizukuBinderWrapper 包装的 PackageInstaller 实例。
     */
    @Throws(Exception::class)
    private fun getPackageInstaller(context: Context): PackageInstaller {
        // 获取 package 服务并包装 Binder
        val packageBinder = ServiceManager.getService("package")
        val wrappedBinder = ShizukuBinderWrapper(packageBinder)
        val packageManager = IPackageManager.Stub.asInterface(wrappedBinder)

        // 获取 IPackageInstaller 并包装
        val iPackageInstaller = IPackageInstaller.Stub.asInterface(
            ShizukuBinderWrapper(packageManager.packageInstaller.asBinder())
        )

        // 获取 installer package name（用于 PackageInstaller 构造函数）
        val installerPackageName = getInstallerPackage(context).ifEmpty { "com.android.shell" }
        // 目标用户：启用「指定用户安装」时使用配置的目标 userId；「所有用户」的会话宿主仍是当前用户
        val userId = InstallUserOptions.customTargetUserId(context)
            ?.takeIf { !InstallUserOptions.isAllUsers(it) }
            ?: android.os.Process.myUid() / 100000

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val ctor = PackageInstaller::class.java.getDeclaredConstructor(
                IPackageInstaller::class.java,
                String::class.java,
                String::class.java,
                Int::class.java
            )
            ctor.isAccessible = true
            ctor.newInstance(iPackageInstaller, installerPackageName, null, userId)
        } else {
            val ctor = PackageInstaller::class.java.getDeclaredConstructor(
                IPackageInstaller::class.java,
                String::class.java,
                Int::class.java
            )
            ctor.isAccessible = true
            ctor.newInstance(iPackageInstaller, installerPackageName, userId)
        }
    }

    /**
     * 根据用户配置的请求者包名，设置 SessionParams 的 originating UID。
     * 与 InstallerX 的 config.callingFromUid?.let { params.setOriginatingUid(it) } 一致。
     */
    private fun applyRequesterUid(
        context: Context,
        params: PackageInstaller.SessionParams,
        callback: InstallCallback,
        restrictToSelf: Boolean = false
    ) {
        val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        val enableCustomRequester = prefs.getBoolean("enable_custom_requester_package", false)

        if (!enableCustomRequester) {
            return
        }

        val requesterPackage = prefs.getString("requester_package", null)?.ifEmpty { null } ?: return

        try {
            val uid = context.packageManager.getPackageUid(requesterPackage, 0)
            if (uid < 0) {
                callback.onProgress("Requester: $requesterPackage UID not found (not installed?)")
                return
            }

            // 自建会话只能声明自身 UID，其他应用的 UID 会被系统拒绝
            if (restrictToSelf && uid != android.os.Process.myUid()) {
                callback.onProgress("Requester: '$requesterPackage' skipped (app-owned session only accepts own UID)")
                return
            }

            // 方式一：直接设置 originatingUid 字段（public @hide field）
            try {
                val originatingUidField = PackageInstaller.SessionParams::class.java
                    .getDeclaredField("originatingUid")
                originatingUidField.isAccessible = true
                originatingUidField.setInt(params, uid)
                callback.onProgress("Requester UID set: $requesterPackage -> uid=$uid")
                return
            } catch (_: Exception) {}

            // 方式二：回退到 setOriginatingUid 方法
            try {
                val method = PackageInstaller.SessionParams::class.java
                    .getDeclaredMethod("setOriginatingUid", Int::class.javaPrimitiveType!!)
                method.isAccessible = true
                method.invoke(params, uid)
                callback.onProgress("Requester UID set: $requesterPackage -> uid=$uid")
            } catch (e: Exception) {
                callback.onProgress("Requester: setOriginatingUid not available: ${e.message}")
            }
        } catch (_: PackageManager.NameNotFoundException) {
            callback.onProgress("Requester: '$requesterPackage' not installed on this device")
        } catch (e: Exception) {
            callback.onProgress("Requester: failed for $requesterPackage: ${e.message}")
        }
    }

    /**
     * 通过反射替换 Session 内部的 mSession Binder，
     * 使其操作也经过 ShizukuBinderWrapper（确保 write/commit 等操作拥有系统权限）。
     *
     * 与 InstallerX 的 setSessionIBinder 一致。
     */
    @Throws(Exception::class)
    private fun wrapSessionBinder(session: PackageInstaller.Session) {
        val sessionClass = session.javaClass
        val mSessionField = sessionClass.getDeclaredField("mSession")
        mSessionField.isAccessible = true
        val originalInterface = mSessionField.get(session) as? IInterface ?: return
        val originalBinder = originalInterface.asBinder()
        val wrappedBinder = ShizukuBinderWrapper(originalBinder)
        val wrappedSession = IPackageInstallerSession.Stub.asInterface(wrappedBinder)
        mSessionField.set(session, wrappedSession)
    }

    // ==================== Shell 命令回退方案 ====================

    @Throws(Exception::class)
    private fun installSingleApkViaShell(
        context: Context,
        apkFile: File,
        replaceExisting: Boolean,
        grantPermissions: Boolean,
        allowDowngrade: Boolean,
        callback: InstallCallback
    ) {
        callback.onProgress("Falling back to shell pm install...")

        val createCmd = StringBuilder("pm install-create ")
            .append(InstallFlagOptions.userArgument(context))
            .append(
                InstallFlagOptions.shellFlags(
                    context, replaceExisting, grantPermissions, allowDowngrade
                )
            )

        val installerPackage = getInstallerPackage(context)
        if (installerPackage.isNotEmpty()) {
            createCmd.append(" -i ").append(installerPackage)
        }

        callback.onProgress("Creating install session: $createCmd")
        val createOutput = executeCommand(context, createCmd.toString())

        if (!createOutput.contains("Success")) {
            throw Exception(context.getString(R.string.install_failed, createOutput))
        }

        val sessionId = createOutput.substring(
            createOutput.indexOf("[") + 1,
            createOutput.indexOf("]")
        )
        callback.onProgress("Session ID: $sessionId")

        val writeCmd = "pm install-write -S ${apkFile.length()} $sessionId base.apk -"
        callback.onProgress("Writing APK data...")
        val writeOutput = executeCommandWithInput(context, writeCmd, apkFile)

        if (!writeOutput.contains("Success")) {
            throw Exception(context.getString(R.string.install_failed, writeOutput))
        }

        callback.onProgress("Submitting install...")
        val commitOutput = executeCommand(context, "pm install-commit $sessionId")

        if (!commitOutput.lowercase().contains("success")) {
            throw Exception(context.getString(R.string.install_failed, commitOutput))
        }
    }

    @Throws(Exception::class)
    private fun installXapkViaShell(
        context: Context,
        xapkPath: String,
        replaceExisting: Boolean,
        grantPermissions: Boolean,
        allowDowngrade: Boolean,
        callback: InstallCallback
    ) {
        val extracted = XapkInstaller.extractXapk(context, xapkPath)
        callback.onProgress(
            "Extraction complete, ${extracted.apks.size} APKs found (shell fallback)"
        )

        try {
            // 按包名分组：每个包的 base + splits 单独走一次会话
            val groups = PackageInfoHelper.groupByPackageName(context, extracted.apks)
            if (groups.size > 1) {
                callback.onProgress("Container contains ${groups.size} packages, installing one by one...")
            }

            var groupIndex = 0
            for ((packageName, apks) in groups) {
                groupIndex++
                val dexMetadata = extracted.firstDexMetadataFor(apks)
                if (dexMetadata != null) {
                    callback.onProgress("Dex metadata matched: ${dexMetadata.name}")
                }
                try {
                    try {
                        installPackageGroupViaShell(
                            context, apks, dexMetadata,
                            replaceExisting, grantPermissions, allowDowngrade, callback
                        )
                    } catch (groupError: Exception) {
                        // 元数据不被接受时退回不带元数据的会话，避免整包安装失败
                        if (dexMetadata == null) throw groupError
                        callback.onProgress(
                            "Install with dex metadata failed: ${groupError.message}; retrying without it"
                        )
                        installPackageGroupViaShell(
                            context, apks, null,
                            replaceExisting, grantPermissions, allowDowngrade, callback
                        )
                    }
                } catch (e: Exception) {
                    throw Exception("[$groupIndex/${groups.size}] $packageName: ${e.message}", e)
                }
            }
        } finally {
            // 解压产物若不回收，会永久占满 cacheDir/xapk_temp
            XapkInstaller.cleanupTempFiles(extracted.all)
        }
    }

    /**
     * 通过 shell 的 pm 会话命令安装单个包（base + splits）。
     *
     * 必须逐包调用：多个基准 APK 写入同一个会话会被系统拒绝
     * （INSTALL_FAILED_INVALID_APK: Split null was defined multiple times）。
     */
    @Throws(Exception::class)
    private fun installPackageGroupViaShell(
        context: Context,
        apks: List<File>,
        dexMetadata: File?,
        replaceExisting: Boolean,
        grantPermissions: Boolean,
        allowDowngrade: Boolean,
        callback: InstallCallback
    ) {
        val createCmd = StringBuilder("pm install-create ")
            .append(InstallFlagOptions.userArgument(context))
            .append(
                InstallFlagOptions.shellFlags(
                    context, replaceExisting, grantPermissions, allowDowngrade
                )
            )

        val installerPackage = getInstallerPackage(context)
        if (installerPackage.isNotEmpty()) {
            createCmd.append(" -i ").append(installerPackage)
        }

        callback.onProgress("Creating install session")
        val createOutput = executeCommand(context, createCmd.toString())

        if (!createOutput.contains("Success")) {
            throw Exception(context.getString(R.string.install_failed, createOutput))
        }

        val sessionId = createOutput.substring(
            createOutput.indexOf("[") + 1,
            createOutput.indexOf("]")
        )
        callback.onProgress("Session ID: $sessionId")

        for ((index, apkFile) in apks.withIndex()) {
            callback.onProgress("[${index + 1}/${apks.size}] ${apkFile.name}")
            val writeCmd = "pm install-write -S ${apkFile.length()} $sessionId ${apkFile.name} -"
            val writeOutput = executeCommandWithInput(context, writeCmd, apkFile)
            if (!writeOutput.contains("Success")) {
                throw Exception(context.getString(R.string.install_failed, "${apkFile.name}: $writeOutput"))
            }
        }

        // dex 元数据按同名写入会话，供系统在提交时作为 ART 元数据配对
        if (dexMetadata != null) {
            callback.onProgress("Writing dex metadata ${dexMetadata.name}...")
            val dmWriteCmd = "pm install-write -S ${dexMetadata.length()} " +
                "$sessionId ${dexMetadata.name} -"
            val dmOutput = executeCommandWithInput(context, dmWriteCmd, dexMetadata)
            if (!dmOutput.contains("Success")) {
                throw Exception(context.getString(R.string.install_failed, "${dexMetadata.name}: $dmOutput"))
            }
        }

        callback.onProgress("Submitting install...")
        val commitOutput = executeCommand(context, "pm install-commit $sessionId")

        if (!commitOutput.lowercase().contains("success")) {
            throw Exception(context.getString(R.string.install_failed, commitOutput))
        }
    }

    // ==================== 配置读取 ====================

    private fun getInstallerPackage(context: Context): String {
        val sharedPreferences = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        val enableCustomPackageName = sharedPreferences.getBoolean("enable_custom_package_name", true)

        if (!enableCustomPackageName) {
            return "com.android.shell"
        }

        val installerPackage = sharedPreferences.getString("installer_package", "")
        if (installerPackage.isNullOrEmpty()) {
            return "com.android.shell"
        }

        return installerPackage
    }
}
