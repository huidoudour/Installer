package bin.mt.file.content

import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

class MTDataFilesProvider : DocumentsProvider() {

    private lateinit var packageName: String
    private lateinit var dataDir: File
    private var userDeDataDir: File? = null
    private var androidDataDir: File? = null
    private var androidObbDir: File? = null

    override fun attachInfo(context: Context, info: ProviderInfo) {
        super.attachInfo(context, info)
        packageName = context.packageName
        dataDir = context.filesDir.parentFile!!
        // 不硬编码 "/data/" 路径：按 dataDir 的父目录结构推导同级 user_de 目录，
        // 典型结构为 .../user/<userId>/<package> -> .../user_de/<userId>/<package>
        val userDir = dataDir.parentFile
        val dataRoot = userDir?.parentFile?.parentFile
        if (userDir?.parentFile?.name == "user" && dataRoot != null) {
            userDeDataDir = File(dataRoot, "user_de/${userDir.name}/${dataDir.name}")
        }
        val externalFilesDir = context.getExternalFilesDir(null)
        if (externalFilesDir != null) {
            androidDataDir = externalFilesDir.parentFile
        }
        androidObbDir = context.obbDir
    }

    /**
     * 返回null表示在根目录
     */
    @Throws(FileNotFoundException::class)
    private fun getFileForDocId(docId: String): File? = getFileForDocId(docId, true)

    /**
     * 返回null表示在根目录
     */
    @Throws(FileNotFoundException::class)
    private fun getFileForDocId(docId: String, checkExists: Boolean): File? {
        var filename = docId
        if (filename.startsWith(packageName)) {
            filename = filename.substring(packageName.length)
        } else {
            throw FileNotFoundException("$docId not found")
        }
        if (filename.startsWith("/")) {
            filename = filename.substring(1)
        }
        if (filename.isEmpty()) {
            return null
        }
        val f = resolveFile(filename) ?: throw FileNotFoundException("$docId not found")
        if (checkExists) {
            try {
                // 不能用File.exists: 如果file是个link，且目标无法访问，则exists返回false
                Os.lstat(f.path)
            } catch (_: Exception) {
                throw FileNotFoundException("$docId not found")
            }
        }
        return f
    }

    /**
     * 根据去掉包名前缀后的相对路径文件名，解析出对应的根目录 File。
     * 返回 null 表示无法匹配已知的根类型。
     */
    private fun resolveFile(filename: String): File? {
        val i = filename.indexOf('/')
        val type: String
        val subPath: String
        if (i == -1) {
            type = filename
            subPath = ""
        } else {
            type = filename.substring(0, i)
            subPath = filename.substring(i + 1)
        }
        return when {
            type.equals("data", ignoreCase = true) -> File(dataDir, subPath)
            type.equals("android_data", ignoreCase = true) && androidDataDir != null ->
                File(androidDataDir, subPath)
            type.equals("android_obb", ignoreCase = true) && androidObbDir != null ->
                File(androidObbDir, subPath)
            type.equals("user_de_data", ignoreCase = true) && userDeDataDir != null ->
                File(userDeDataDir, subPath)
            else -> null
        }
    }

    override fun queryRoots(projection: Array<String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION)
        val ctx = context ?: return result
        val applicationInfo = ctx.applicationInfo
        val applicationName = applicationInfo.loadLabel(ctx.packageManager).toString()
        val row = result.newRow()
        row.add(Root.COLUMN_ROOT_ID, packageName)
        row.add(Root.COLUMN_DOCUMENT_ID, packageName)
        row.add(Root.COLUMN_SUMMARY, packageName)
        row.add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD)
        row.add(Root.COLUMN_TITLE, applicationName)
        row.add(Root.COLUMN_MIME_TYPES, "*/*")
        row.add(Root.COLUMN_ICON, applicationInfo.icon)
        return result
    }

    @Throws(FileNotFoundException::class)
    override fun queryDocument(documentId: String, projection: Array<String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        includeFile(result, documentId, null)
        return result
    }

    @Throws(FileNotFoundException::class)
    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<String>?,
        sortOrder: String?,
    ): Cursor {
        val parentId = if (parentDocumentId.endsWith("/")) {
            parentDocumentId.substring(0, parentDocumentId.length - 1)
        } else {
            parentDocumentId
        }
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val parent = getFileForDocId(parentId)
        if (parent == null) {
            includeFile(result, "$parentId/data", dataDir)
            val androidData = androidDataDir
            if (androidData != null && androidData.exists()) {
                includeFile(result, "$parentId/android_data", androidData)
            }
            val androidObb = androidObbDir
            if (androidObb != null && androidObb.exists()) {
                includeFile(result, "$parentId/android_obb", androidObb)
            }
            val userDeData = userDeDataDir
            if (userDeData != null && userDeData.exists()) {
                includeFile(result, "$parentId/user_de_data", userDeData)
            }
        } else {
            parent.listFiles()?.forEach { file ->
                includeFile(result, "$parentId/${file.name}", file)
            }
        }
        return result
    }

    @Throws(FileNotFoundException::class)
    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor {
        val file = getFileForDocId(documentId, false)
            ?: throw FileNotFoundException("$documentId not found")
        return ParcelFileDescriptor.open(file, parseFileMode(mode))
    }

    override fun onCreate(): Boolean = true

    @Throws(FileNotFoundException::class)
    override fun createDocument(
        parentDocumentId: String,
        mimeType: String,
        displayName: String,
    ): String {
        val parent = getFileForDocId(parentDocumentId)
        if (parent != null) {
            var newFile = File(parent, displayName)
            var noConflictId = 2
            while (newFile.exists()) {
                newFile = File(parent, "$displayName (${noConflictId++})")
            }
            try {
                val succeeded = if (Document.MIME_TYPE_DIR == mimeType) {
                    newFile.mkdir()
                } else {
                    newFile.createNewFile()
                }
                if (succeeded) {
                    return if (parentDocumentId.endsWith("/")) {
                        "$parentDocumentId${newFile.name}"
                    } else {
                        "$parentDocumentId/${newFile.name}"
                    }
                }
            } catch (e: IOException) {
                Log.e(TAG, "Failed to create document in $parentDocumentId with name $displayName", e)
            }
        }
        throw FileNotFoundException("Failed to create document in $parentDocumentId with name $displayName")
    }

    @Throws(FileNotFoundException::class)
    override fun deleteDocument(documentId: String) {
        val file = getFileForDocId(documentId)
        if (file == null || !deleteFile(file)) {
            throw FileNotFoundException("Failed to delete document $documentId")
        }
    }

    @Throws(FileNotFoundException::class)
    override fun removeDocument(documentId: String, parentDocumentId: String?) {
        deleteDocument(documentId)
    }

    @Throws(FileNotFoundException::class)
    override fun renameDocument(documentId: String, displayName: String?): String {
        val file = getFileForDocId(documentId)
        if (file != null && displayName != null) {
            val target = File(file.parentFile, displayName)
            if (file.renameTo(target)) {
                val i = documentId.lastIndexOf('/', documentId.length - 2)
                return "${documentId.substring(0, i)}/$displayName"
            }
        }
        throw FileNotFoundException("Failed to rename document $documentId to $displayName")
    }

    @Throws(FileNotFoundException::class)
    override fun moveDocument(
        sourceDocumentId: String,
        sourceParentDocumentId: String?,
        targetParentDocumentId: String,
    ): String? {
        val sourceFile = getFileForDocId(sourceDocumentId)
        val targetDir = getFileForDocId(targetParentDocumentId)
        if (sourceFile != null && targetDir != null) {
            val targetFile = File(targetDir, sourceFile.name)
            if (!targetFile.exists() && sourceFile.renameTo(targetFile)) {
                return if (targetParentDocumentId.endsWith("/")) {
                    "$targetParentDocumentId${targetFile.name}"
                } else {
                    "$targetParentDocumentId/${targetFile.name}"
                }
            }
        }
        throw FileNotFoundException("Filed to move document $sourceDocumentId to $targetParentDocumentId")
    }

    @Throws(FileNotFoundException::class)
    override fun getDocumentType(documentId: String): String {
        val file = getFileForDocId(documentId)
        return if (file == null) Document.MIME_TYPE_DIR else getMimeType(file)
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        documentId.startsWith(parentDocumentId)

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        super.call(method, arg, extras)?.let { return it }
        if (!method.startsWith("mt:")) {
            return null
        }
        val out = Bundle()
        try {
            if (extras == null) {
                out.putBoolean("result", false)
                out.putString("message", "Missing extras")
                return out
            }
            val uri = getUriExtra(extras)
            val pathSegments = uri!!.pathSegments
            val documentId = if (pathSegments.size >= 4) pathSegments[3] else pathSegments[1]
            when (method) {
                METHOD_SET_LAST_MODIFIED -> {
                    val file = getFileForDocId(documentId)
                    if (file == null) {
                        out.putBoolean("result", false)
                    } else {
                        val time = extras.getLong("time")
                        out.putBoolean("result", file.setLastModified(time))
                    }
                }

                METHOD_SET_PERMISSIONS -> {
                    val file = getFileForDocId(documentId)
                    if (file == null) {
                        out.putBoolean("result", false)
                    } else {
                        val permissions = extras.getInt("permissions")
                        try {
                            Os.chmod(file.path, permissions)
                            out.putBoolean("result", true)
                        } catch (e: ErrnoException) {
                            out.putBoolean("result", false)
                            out.putString("message", e.message)
                        }
                    }
                }

                METHOD_CREATE_SYMLINK -> {
                    val file = getFileForDocId(documentId, false)
                    if (file == null) {
                        out.putBoolean("result", false)
                    } else {
                        val path = extras.getString("path")
                        try {
                            Os.symlink(path, file.path)
                            out.putBoolean("result", true)
                        } catch (e: ErrnoException) {
                            out.putBoolean("result", false)
                            out.putString("message", e.message)
                        }
                    }
                }

                else -> {
                    out.putBoolean("result", false)
                    out.putString("message", "Unsupported method: $method")
                }
            }
        } catch (e: Exception) {
            out.putBoolean("result", false)
            out.putString("message", e.toString())
        }
        return out
    }

    /**
     * Add a representation of a file to a cursor.
     *
     * @param result the cursor to modify
     * @param docId  the document ID representing the desired file (maybe null if given file)
     */
    @Throws(FileNotFoundException::class)
    private fun includeFile(result: MatrixCursor, docId: String, fileOrNull: File?) {
        val file = fileOrNull ?: getFileForDocId(docId)
        if (file == null) {
            val row = result.newRow()
            row.add(Document.COLUMN_DOCUMENT_ID, packageName)
            row.add(Document.COLUMN_DISPLAY_NAME, packageName)
            row.add(Document.COLUMN_SIZE, 0L)
            row.add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
            row.add(Document.COLUMN_LAST_MODIFIED, 0)
            row.add(Document.COLUMN_FLAGS, 0)
            return
        }

        var flags = if (file.canWrite()) {
            if (file.isDirectory) {
                Document.FLAG_DIR_SUPPORTS_CREATE
            } else {
                Document.FLAG_SUPPORTS_WRITE
            }
        } else {
            0
        }
        if (file.parentFile?.canWrite() == true) {
            flags = flags or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        }
        val path = file.path
        val displayName: String
        var addExtras = false
        when {
            path == dataDir.path -> displayName = "data"
            androidDataDir?.path == path -> displayName = "android_data"
            androidObbDir?.path == path -> displayName = "android_obb"
            userDeDataDir?.path == path -> displayName = "user_de_data"
            else -> {
                displayName = file.name
                addExtras = true
            }
        }
        val row = result.newRow()
        row.add(Document.COLUMN_DOCUMENT_ID, docId)
        row.add(Document.COLUMN_DISPLAY_NAME, displayName)
        row.add(Document.COLUMN_SIZE, file.length())
        row.add(Document.COLUMN_MIME_TYPE, getMimeType(file))
        row.add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
        row.add(Document.COLUMN_FLAGS, flags)
        row.add(COLUMN_MT_PATH, file.absolutePath)
        if (addExtras) {
            try {
                val sb = StringBuilder()
                val stat = Os.lstat(path)
                sb.append(stat.st_mode)
                    .append("|").append(stat.st_uid)
                    .append("|").append(stat.st_gid)
                if ((stat.st_mode and OsConstants.S_IFMT) == OsConstants.S_IFLNK) {
                    sb.append("|").append(Os.readlink(path))
                }
                row.add(COLUMN_MT_EXTRAS, sb.toString())
            } catch (e: Exception) {
                Log.e(TAG, "Failed to read file extras: $path", e)
            }
        }
    }

    companion object {
        private const val TAG = "MTDataFilesProvider"

        const val COLUMN_MT_EXTRAS = "mt_extras"
        const val COLUMN_MT_PATH = "mt_path"
        const val METHOD_SET_LAST_MODIFIED = "mt:setLastModified"
        const val METHOD_SET_PERMISSIONS = "mt:setPermissions"
        const val METHOD_CREATE_SYMLINK = "mt:createSymlink"

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_MIME_TYPES,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID,
        )

        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE,
            COLUMN_MT_EXTRAS,
        )

        private fun parseFileMode(mode: String): Int = when (mode) {
            "r" -> ParcelFileDescriptor.MODE_READ_ONLY
            "w", "wt" -> ParcelFileDescriptor.MODE_WRITE_ONLY or
                ParcelFileDescriptor.MODE_CREATE or
                ParcelFileDescriptor.MODE_TRUNCATE

            "wa" -> ParcelFileDescriptor.MODE_WRITE_ONLY or
                ParcelFileDescriptor.MODE_CREATE or
                ParcelFileDescriptor.MODE_APPEND

            "rw" -> ParcelFileDescriptor.MODE_READ_WRITE or
                ParcelFileDescriptor.MODE_CREATE

            "rwt" -> ParcelFileDescriptor.MODE_READ_WRITE or
                ParcelFileDescriptor.MODE_CREATE or
                ParcelFileDescriptor.MODE_TRUNCATE

            else -> throw IllegalArgumentException("Invalid mode: $mode")
        }

        private fun deleteFile(file: File): Boolean {
            if (file.isDirectory && !isSymbolicLink(file)) {
                file.listFiles()?.forEach { child ->
                    if (!deleteFile(child)) return false
                }
            }
            return file.delete()
        }

        private fun isSymbolicLink(file: File): Boolean {
            return try {
                val stat = Os.lstat(file.path)
                (stat.st_mode and OsConstants.S_IFMT) == OsConstants.S_IFLNK
            } catch (e: ErrnoException) {
                Log.e(TAG, "Failed to stat file: ${file.path}", e)
                false
            }
        }

        private fun getMimeType(file: File): String {
            if (file.isDirectory) {
                return Document.MIME_TYPE_DIR
            }
            val name = file.name
            val lastDot = name.lastIndexOf('.')
            if (lastDot >= 0) {
                val extension = name.substring(lastDot + 1).lowercase()
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
                if (mime != null) return mime
            }
            return "application/octet-stream"
        }

        /**
         * 读取 extras 中的 uri。
         * API 33 起 Bundle.getParcelable(String) 已弃用，改用带 Class 参数的新重载；
         * 为保证低版本兼容，此处按系统版本分支处理。
         */
        @Suppress("DEPRECATION")
        private fun getUriExtra(extras: Bundle): Uri? {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelable("uri", Uri::class.java)
            } else {
                extras.getParcelable("uri")
            }
        }
    }
}
