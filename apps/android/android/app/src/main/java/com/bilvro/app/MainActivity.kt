package com.bilvro.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NativeActivity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Minimal Kotlin shim around the Rust Slint NativeActivity (`libbilvro_android.so`).
 * Responsibilities:
 *  - Request modern runtime permissions (Nearby Wi-Fi, Notifications, ACCESS_LOCAL_NETWORK on API 37+)
 *  - Acquire/release WifiManager.MulticastLock only while the app is active in foreground
 *  - Bridge Storage Access Framework (SAF) file/folder pickers to Rust instantaneously by
 *    recording metadata-only references at pick time and lazily staging into app-private
 *    cacheDir/outbox/<session>/ when the user taps Send (1 MiB streaming buffer, iterative tree walk)
 *  - Bridge Clipboard, TransferService foreground notifications, and user notifications
 */
class MainActivity : NativeActivity() {
    private data class PendingEntry(
        val uri: Uri,
        val isTree: Boolean,
        val displayName: String,
        val sizeBytes: Long
    )

    private var multicastLock: WifiManager.MulticastLock? = null
    private val pendingUris = ConcurrentHashMap<String, PendingEntry>()
    private val nextPendingId = AtomicLong(1)
    @Volatile
    private var pendingInstallAfterPermission = false

    private external fun nativeOnPickedPaths(joinedPaths: String)
    private external fun nativeOnDestFolderChanged(displayLabel: String)
    private external fun nativeOnQrScanned(rawPayload: String)
    private external fun nativeOnStatusMessage(message: String)
    private external fun nativeOnUpdateProgress(percent: Int, status: String, done: Boolean)
    private external fun nativeVerifyUpdateFile(path: String, expectedBlake3: String): Boolean

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestLanPermissions()
        ensureNotifyChannel()
        cleanupStaleOutbox()
        maybePromptAllFilesAccess()
        handleShareIntent(intent)
    }

    private fun cleanupStaleOutbox() {
        Thread {
            try {
                val outbox = File(cacheDir, "outbox")
                if (outbox.exists()) {
                    outbox.deleteRecursively()
                    Log.d("Bilvro", "Cleaned stale outbox temp dir on startup")
                }
            } catch (e: Exception) {
                Log.d("Bilvro", "cleanupStaleOutbox failed: ${e.message}")
            }
        }.start()
    }

    private fun hasAllFilesAccess(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()
    }

    private fun maybePromptAllFilesAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || hasAllFilesAccess()) return
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_ASKED_ALL_FILES, false)) return
        prefs.edit().putBoolean(KEY_ASKED_ALL_FILES, true).apply()
        runOnUiThread {
            try {
                AlertDialog.Builder(this)
                    .setTitle("Enable instant file sending?")
                    .setMessage(
                        "Allow Bilvro to read your files directly so large videos and nested folders " +
                            "send instantly without making extra temporary copies."
                    )
                    .setPositiveButton("Allow") { _, _ ->
                        requestAllFilesAccess()
                    }
                    .setNegativeButton("Not now", null)
                    .show()
            } catch (e: Exception) {
                Log.d("Bilvro", "All files dialog failed: ${e.message}")
            }
        }
    }

    private fun requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || hasAllFilesAccess()) return
        try {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (e: Exception) {
            Log.d("Bilvro", "ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION failed: ${e.message}")
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (e2: Exception) {
                Log.d("Bilvro", "ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION failed: ${e2.message}")
            }
        }
    }

    private fun resolveDirectPath(uri: Uri, isTree: Boolean): String? {
        if (!hasAllFilesAccess()) return null
        return try {
            val candidate = when (uri.scheme) {
                "file" -> uri.path
                "content" -> when (uri.authority) {
                    "com.android.externalstorage.documents" -> {
                        val docId = if (isTree) {
                            DocumentsContract.getTreeDocumentId(uri)
                        } else {
                            DocumentsContract.getDocumentId(uri)
                        }
                        val split = docId.split(":", limit = 2)
                        val type = split.getOrNull(0).orEmpty()
                        val rel = split.getOrNull(1).orEmpty().trimStart('/')
                        when {
                            type.equals("primary", ignoreCase = true) -> {
                                val root = Environment.getExternalStorageDirectory().absolutePath
                                if (rel.isEmpty()) root else "$root/$rel"
                            }
                            type.isNotEmpty() -> {
                                if (rel.isEmpty()) "/storage/$type" else "/storage/$type/$rel"
                            }
                            else -> null
                        }
                    }
                    "com.android.providers.downloads.documents" -> {
                        val docId = DocumentsContract.getDocumentId(uri)
                        if (docId.startsWith("raw:")) {
                            docId.removePrefix("raw:")
                        } else {
                            null
                        }
                    }
                    else -> null
                }
                else -> null
            } ?: return null

            val f = File(candidate)
            if (f.exists() && f.canRead() && (isTree == f.isDirectory)) {
                f.absolutePath
            } else {
                null
            }
        } catch (e: Exception) {
            Log.d("Bilvro", "resolveDirectPath failed for $uri: ${e.message}")
            null
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        val act = intent?.action ?: return
        if (act != Intent.ACTION_SEND && act != Intent.ACTION_SEND_MULTIPLE) return
        Thread {
            val uris = mutableListOf<Uri>()
            if (act == Intent.ACTION_SEND) {
                @Suppress("DEPRECATION")
                val u = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (u != null) uris.add(u)
            } else {
                @Suppress("DEPRECATION")
                val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (list != null) uris.addAll(list)
            }
            if (uris.isNotEmpty()) {
                val refs = registerFileUris(uris)
                if (refs.isNotEmpty()) {
                    nativeOnPickedPaths(refs.joinToString("\n"))
                } else {
                    nativeOnStatusMessage("Could not read the shared items")
                }
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        acquireMulticastLock()
        if (pendingInstallAfterPermission) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()) {
                pendingInstallAfterPermission = false
                launchUpdateInstaller()
            }
        }
    }

    override fun onPause() {
        releaseMulticastLock()
        super.onPause()
    }

    // ─── Called from Rust via JNI ───────────────────────────────────────────

    @Suppress("unused")
    fun pickFiles() {
        runOnUiThread {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            }
            @Suppress("DEPRECATION")
            startActivityForResult(Intent.createChooser(intent, "Select files to send"), REQ_PICK_FILES)
        }
    }

    @Suppress("unused")
    fun pickFolder() {
        runOnUiThread {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_PICK_FOLDER)
        }
    }

    @Suppress("unused")
    fun pickDestFolder() {
        runOnUiThread {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_PICK_DEST)
        }
    }

    @Suppress("unused")
    fun getSavedDestLabel(): String {
        val raw = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_DEST_TREE_URI, null) ?: return ""
        return try {
            formatTreeLabel(Uri.parse(raw))
        } catch (_: Exception) {
            ""
        }
    }

    @Suppress("unused")
    fun getSavedDestDirectPath(): String {
        val raw = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_DEST_TREE_URI, null) ?: return ""
        return try {
            resolveDirectPath(Uri.parse(raw), isTree = true) ?: ""
        } catch (e: Exception) {
            Log.d("Bilvro", "getSavedDestDirectPath failed: ${e.message}")
            ""
        }
    }

    @Suppress("unused")
    fun exportReceivedDir(stagingPath: String): Boolean {
        val raw = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_DEST_TREE_URI, null) ?: return false
        val treeUri = try {
            Uri.parse(raw)
        } catch (_: Exception) {
            return false
        }
        val rootDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (_: Exception) {
            return false
        }
        val srcRoot = File(stagingPath)
        if (!srcRoot.exists() || !srcRoot.isDirectory) return false
        val folderLabel = try {
            formatTreeLabel(treeUri)
        } catch (_: Exception) {
            "selected folder"
        }
        val buf = ByteArray(1024 * 1024)
        nativeOnStatusMessage("Saving to $folderLabel…")
        val ok = exportDirRecursive(treeUri, rootDocId, srcRoot, buf, folderLabel)
        if (ok) {
            srcRoot.deleteRecursively()
        } else {
            Log.d("Bilvro", "exportReceivedDir finished with errors for $stagingPath")
        }
        return ok
    }

    private fun exportDirRecursive(
        treeUri: Uri,
        parentDocId: String,
        localDir: File,
        buf: ByteArray,
        folderLabel: String
    ): Boolean {
        val children = localDir.listFiles() ?: return true
        var allOk = true
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        for (entry in children) {
            if (entry.isDirectory) {
                val subUri = findOrCreateChildDir(treeUri, parentDocId, entry.name)
                if (subUri == null) {
                    allOk = false
                    continue
                }
                val subId = DocumentsContract.getDocumentId(subUri)
                if (!exportDirRecursive(treeUri, subId, entry, buf, folderLabel)) {
                    allOk = false
                }
            } else if (entry.isFile) {
                nativeOnStatusMessage("Saving to $folderLabel: ${entry.name}…")
                val outUri = try {
                    DocumentsContract.createDocument(
                        contentResolver,
                        parentUri,
                        "application/octet-stream",
                        entry.name
                    )
                } catch (e: Exception) {
                    Log.d("Bilvro", "createDocument failed for ${entry.name}: ${e.message}")
                    null
                }
                if (outUri == null) {
                    allOk = false
                    continue
                }
                try {
                    entry.inputStream().use { input ->
                        contentResolver.openOutputStream(outUri)?.use { output ->
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                output.write(buf, 0, n)
                            }
                        } ?: run { allOk = false }
                    }
                } catch (e: Exception) {
                    Log.d("Bilvro", "Export copy failed for ${entry.name}: ${e.message}")
                    allOk = false
                }
            }
        }
        return allOk
    }

    private fun findOrCreateChildDir(treeUri: Uri, parentDocId: String, name: String): Uri? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        try {
            contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val mime = c.getString(2) ?: ""
                    val disp = c.getString(1) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR && disp == name) {
                        return DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(0))
                    }
                }
            }
        } catch (_: Exception) {
        }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        return try {
            DocumentsContract.createDocument(
                contentResolver,
                parentUri,
                DocumentsContract.Document.MIME_TYPE_DIR,
                name
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun formatTreeLabel(treeUri: Uri): String {
        val docId = DocumentsContract.getTreeDocumentId(treeUri)
        val clean = docId.substringAfter(':')
        return if (clean.isBlank()) "Selected folder" else clean
    }

    @Suppress("unused")
    fun copyToClipboard(text: String) {
        runOnUiThread {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Bilvro", text))
        }
    }

    @Suppress("unused")
    fun scanQrCode() {
        runOnUiThread {
            try {
                val options = GmsBarcodeScannerOptions.Builder()
                    .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                    .enableAutoZoom()
                    .build()
                val scanner = GmsBarcodeScanning.getClient(this, options)
                scanner.startScan()
                    .addOnSuccessListener { barcode ->
                        val raw = barcode.rawValue?.trim().orEmpty()
                        if (raw.isNotEmpty()) {
                            nativeOnQrScanned(raw)
                        }
                    }
                    .addOnFailureListener {
                        // User cancelled or Play Services scanner unavailable; manual 4-digit entry works.
                    }
            } catch (_: Exception) {
            }
        }
    }

    @Suppress("unused")
    fun startTransferService() {
        runOnUiThread {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val intent = Intent(this, TransferService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        }
    }

    @Suppress("unused")
    fun stopTransferService() {
        runOnUiThread {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            stopService(Intent(this, TransferService::class.java))
        }
    }

    @Suppress("unused")
    fun getAvailableDiskBytes(path: String): Long {
        return try {
            val f = File(path)
            val target = if (f.exists()) f else (f.parentFile ?: filesDir)
            val stat = StatFs(target.absolutePath)
            stat.availableBytes
        } catch (_: Exception) {
            -1L
        }
    }

    @Suppress("unused")
    fun getClipboardText(): String {
        return try {
            val cm = getSystemService(ClipboardManager::class.java) ?: return ""
            val item = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0) ?: return ""
            item.coerceToText(this)?.toString() ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    @Suppress("unused")
    fun requestBatteryOptimizationExemption() {
        runOnUiThread {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val pm = getSystemService(PowerManager::class.java)
                    if (pm != null && pm.isIgnoringBatteryOptimizations(packageName)) {
                        return@runOnUiThread
                    }
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                }
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                } catch (_: Exception) {
                }
            }
        }
    }

    @Suppress("unused")
    fun logDebug(message: String) {
        Log.d("Bilvro", message)
    }

    @Suppress("unused")
    fun showNotification(title: String, body: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val n = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, NOTIFY_CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(body)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setAutoCancel(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle(title)
                .setContentText(body)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setAutoCancel(true)
                .build()
        }
        nm.notify((System.currentTimeMillis() and 0x7FFF).toInt(), n)
    }

    @Suppress("unused")
    fun openReceiveFolder() {
        runOnUiThread {
            try {
                val saved = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getString(KEY_DEST_TREE_URI, null)
                val targetUri = if (saved != null) {
                    Uri.parse(saved)
                } else {
                    Uri.parse("content://com.android.externalstorage.documents/root/primary")
                }
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(targetUri, "vnd.android.document/root")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(intent)
            } catch (_: Exception) {
                // Fallback: open Downloads UI if available
                try {
                    startActivity(Intent("android.intent.action.VIEW_DOWNLOADS"))
                } catch (_: Exception) {
                }
            }
        }
    }

    // ─── SAF Result Handling ────────────────────────────────────────────────

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK || data == null) return

        when (requestCode) {
            REQ_PICK_FILES -> {
                val uris = mutableListOf<Uri>()
                data.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i)?.uri?.let { uris.add(it) }
                    }
                } ?: data.data?.let { uris.add(it) }
                if (uris.isNotEmpty()) {
                    Thread {
                        val refs = registerFileUris(uris)
                        if (refs.isNotEmpty()) {
                            nativeOnPickedPaths(refs.joinToString("\n"))
                        } else {
                            nativeOnStatusMessage("Could not add selected files")
                        }
                    }.start()
                }
            }
            REQ_PICK_FOLDER -> {
                val treeUri = data.data ?: return
                Thread {
                    val ref = registerTreeUri(treeUri)
                    if (ref != null) {
                        nativeOnPickedPaths(ref)
                    } else {
                        nativeOnStatusMessage("Could not read selected folder")
                    }
                }.start()
            }
            REQ_PICK_DEST -> {
                val treeUri = data.data ?: return
                try {
                    val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    contentResolver.takePersistableUriPermission(treeUri, takeFlags)
                } catch (_: Exception) {
                }
                getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_DEST_TREE_URI, treeUri.toString())
                    .apply()
                val label = try {
                    formatTreeLabel(treeUri)
                } catch (_: Exception) {
                    "Selected folder"
                }
                nativeOnDestFolderChanged(label)
            }
        }
    }

    private fun tryTakePersistableRead(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
            // Some providers (e.g. Share Sheet grants) do not support persistable permissions;
            // the temporary read grant remains valid for this process/activity session.
        }
    }

    private fun registerFileUris(uris: List<Uri>): List<String> {
        val refs = mutableListOf<String>()
        var directCount = 0
        for (uri in uris) {
            val direct = resolveDirectPath(uri, isTree = false)
            if (direct != null) {
                refs.add(direct)
                directCount++
                continue
            }
            tryTakePersistableRead(uri)
            val id = "f${nextPendingId.getAndIncrement()}"
            val meta = queryFileMeta(uri)
            val displayName = sanitizeDisplayName(meta.first ?: "file_${refs.size + 1}")
            val sizeBytes = meta.second.coerceAtLeast(0L)
            pendingUris[id] = PendingEntry(
                uri = uri,
                isTree = false,
                displayName = displayName,
                sizeBytes = sizeBytes
            )
            refs.add("saf_ref:$id|f|$sizeBytes|$displayName")
        }
        Log.d("Bilvro", "Registered ${refs.size} file(s) (direct=$directCount, saf=${refs.size - directCount})")
        return refs
    }

    private fun registerTreeUri(treeUri: Uri): String? {
        val direct = resolveDirectPath(treeUri, isTree = true)
        if (direct != null) {
            Log.d("Bilvro", "Resolved folder directly (zero-copy): $direct")
            return direct
        }
        tryTakePersistableRead(treeUri)
        val rootId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (e: Exception) {
            Log.d("Bilvro", "getTreeDocumentId failed for $treeUri: ${e.message}")
            return null
        }
        val rootDocName = try {
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
            queryFileMeta(docUri).first
        } catch (_: Exception) {
            null
        }
        val fallbackName = rootId.substringAfterLast(':').substringAfterLast('/').ifBlank { "Folder" }
        val displayName = sanitizeDisplayName(rootDocName ?: fallbackName)
        val id = "d${nextPendingId.getAndIncrement()}"
        pendingUris[id] = PendingEntry(
            uri = treeUri,
            isTree = true,
            displayName = displayName,
            sizeBytes = 0L
        )
        Log.d("Bilvro", "Registered folder ref $id ($displayName) via SAF fallback")
        return "saf_ref:$id|d|0|$displayName"
    }

    @Suppress("unused")
    fun removePendingUri(id: String) {
        pendingUris.remove(id)
    }

    @Suppress("unused")
    fun clearPendingUris() {
        pendingUris.clear()
    }

    @Suppress("unused")
    fun stagePendingUri(id: String): String {
        val entry = pendingUris[id]
        if (entry == null) {
            Log.d("Bilvro", "stagePendingUri: missing pending id=$id")
            return ""
        }
        val direct = resolveDirectPath(entry.uri, entry.isTree)
        if (direct != null) {
            Log.d("Bilvro", "Zero-copy direct path for $id: $direct")
            return direct
        }
        return if (entry.isTree) {
            stageTreeUri(entry.uri, entry.displayName)?.absolutePath ?: ""
        } else {
            stageSingleFileUri(entry.uri, entry.displayName, entry.sizeBytes) ?: ""
        }
    }

    private fun stageSingleFileUri(uri: Uri, rawName: String, expectedSize: Long): String? {
        val outboxDir = File(cacheDir, "outbox/s_${System.currentTimeMillis()}_${nextPendingId.getAndIncrement()}").apply {
            mkdirs()
        }
        val safeName = sanitizeSegment(rawName)
        val outFile = uniqueFileIn(outboxDir, safeName)

        if (expectedSize > 0L) {
            val avail = try {
                StatFs(outboxDir.absolutePath).availableBytes
            } catch (_: Exception) {
                -1L
            }
            if (avail in 1 until expectedSize) {
                Log.d("Bilvro", "Not enough cache space for $safeName (need $expectedSize, avail $avail)")
                nativeOnStatusMessage("Not enough storage space to prepare $safeName")
                outboxDir.deleteRecursively()
                return null
            }
        }

        val buf = ByteArray(1024 * 1024)
        return try {
            val input = contentResolver.openInputStream(uri)
            if (input == null) {
                Log.d("Bilvro", "openInputStream returned null for $uri ($safeName)")
                nativeOnStatusMessage("Could not open $safeName")
                outboxDir.deleteRecursively()
                return null
            }
            input.use { src ->
                outFile.outputStream().use { dst ->
                    while (true) {
                        val n = src.read(buf)
                        if (n <= 0) break
                        dst.write(buf, 0, n)
                    }
                }
            }
            if (outFile.exists()) {
                Log.d("Bilvro", "Staged file $safeName (${outFile.length()} bytes)")
                outFile.absolutePath
            } else {
                null
            }
        } catch (e: Exception) {
            Log.d("Bilvro", "Failed staging file $safeName: ${e.javaClass.simpleName}: ${e.message}")
            nativeOnStatusMessage("Failed preparing $safeName: ${e.message ?: "read error"}")
            outFile.delete()
            outboxDir.deleteRecursively()
            null
        }
    }

    private fun stageTreeUri(treeUri: Uri, preferredRootName: String): File? {
        val rootId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (e: Exception) {
            Log.d("Bilvro", "stageTreeUri getTreeDocumentId failed: ${e.message}")
            nativeOnStatusMessage("Could not read folder contents")
            return null
        }
        val rootName = sanitizeSegment(preferredRootName.ifBlank { "Folder" })
        val outRoot = File(
            cacheDir,
            "outbox/d_${System.currentTimeMillis()}_${nextPendingId.getAndIncrement()}/$rootName"
        ).apply { mkdirs() }

        val buf = ByteArray(1024 * 1024)
        val stack = ArrayDeque<Pair<String, File>>()
        val visited = HashSet<String>()
        stack.addLast(Pair(rootId, outRoot))
        visited.add(rootId)

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        var filesCopied = 0
        var filesFailed = 0
        var dirsVisited = 0

        nativeOnStatusMessage("Preparing folder $rootName…")

        while (stack.isNotEmpty()) {
            val (docId, targetDir) = stack.removeLast()
            dirsVisited++
            val childrenUri = try {
                DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            } catch (e: Exception) {
                Log.d("Bilvro", "buildChildDocumentsUriUsingTree failed for $docId: ${e.message}")
                continue
            }
            try {
                val cursor = contentResolver.query(childrenUri, projection, null, null, null)
                if (cursor == null) {
                    Log.d("Bilvro", "query returned null cursor for $childrenUri")
                    continue
                }
                cursor.use { c ->
                    val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    while (c.moveToNext()) {
                        val childId = if (idIdx >= 0) c.getString(idIdx) else null
                        if (childId.isNullOrEmpty()) continue
                        val rawName = (if (nameIdx >= 0) c.getString(nameIdx) else null)
                            ?: childId.substringAfterLast('/')
                        val name = sanitizeSegment(rawName)
                        val mime = (if (mimeIdx >= 0) c.getString(mimeIdx) else null).orEmpty()

                        if (mime.equals(DocumentsContract.Document.MIME_TYPE_DIR, ignoreCase = true)) {
                            if (visited.add(childId)) {
                                val subDir = uniqueDirIn(targetDir, name).apply { mkdirs() }
                                stack.addLast(Pair(childId, subDir))
                            }
                        } else {
                            val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                            val outFile = uniqueFileIn(targetDir, name)
                            try {
                                val input = contentResolver.openInputStream(childUri)
                                if (input == null) {
                                    filesFailed++
                                    Log.d("Bilvro", "openInputStream null for $childId ($name)")
                                    continue
                                }
                                input.use { src ->
                                    outFile.outputStream().use { dst ->
                                        while (true) {
                                            val n = src.read(buf)
                                            if (n <= 0) break
                                            dst.write(buf, 0, n)
                                        }
                                    }
                                }
                                filesCopied++
                                if (filesCopied % 10 == 0) {
                                    nativeOnStatusMessage("Preparing $rootName ($filesCopied files)…")
                                }
                            } catch (e: Exception) {
                                filesFailed++
                                outFile.delete()
                                Log.d("Bilvro", "Failed copying $name ($childId): ${e.javaClass.simpleName}: ${e.message}")
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.d("Bilvro", "Query failed for folder $docId: ${e.javaClass.simpleName}: ${e.message}")
            }
        }

        Log.d("Bilvro", "Staged folder $rootName: dirs=$dirsVisited copied=$filesCopied failed=$filesFailed")
        if (filesCopied == 0 && filesFailed > 0) {
            nativeOnStatusMessage("Could not read files in $rootName")
            outRoot.deleteRecursively()
            return null
        }
        return outRoot
    }

    private fun uniqueFileIn(dir: File, safeName: String): File {
        var outFile = File(dir, safeName)
        var idx = 1
        while (outFile.exists()) {
            val dot = safeName.lastIndexOf('.')
            outFile = if (dot > 0) {
                File(dir, "${safeName.substring(0, dot)}_$idx${safeName.substring(dot)}")
            } else {
                File(dir, "${safeName}_$idx")
            }
            idx++
        }
        return outFile
    }

    private fun uniqueDirIn(dir: File, safeName: String): File {
        var outDir = File(dir, safeName)
        var idx = 1
        while (outDir.exists() && !outDir.isDirectory) {
            outDir = File(dir, "${safeName}_$idx")
            idx++
        }
        return outDir
    }

    private fun queryFileMeta(uri: Uri): Pair<String?, Long> {
        var name: String? = null
        var size = -1L
        try {
            contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) name = c.getString(nameIdx)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        } catch (e: Exception) {
            Log.d("Bilvro", "queryFileMeta failed for $uri: ${e.message}")
        }
        return Pair(name, size)
    }

    private fun sanitizeDisplayName(name: String): String {
        val cleaned = name.replace(Regex("[\\r\\n]+"), " ").trim()
        return if (cleaned.isEmpty()) "item" else cleaned
    }

    private fun sanitizeSegment(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]"), "_").trim()
        return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "item" else cleaned
    }

    // ─── Permissions & MulticastLock ────────────────────────────────────────

    private fun requestLanPermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (Build.VERSION.SDK_INT >= 37) {
            val perm = "android.permission.ACCESS_LOCAL_NETWORK"
            if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
                needed.add(perm)
            }
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), 1001)
        }
    }

    private fun ensureNotifyChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                NOTIFY_CHANNEL_ID,
                "Bilvro Alerts",
                NotificationManager.IMPORTANCE_DEFAULT
            )
            nm.createNotificationChannel(channel)
        }
    }

    @Suppress("unused")
    fun downloadAndInstallUpdate(url: String, expectedBlake3: String) {
        Thread {
            try {
                nativeOnUpdateProgress(0, "Starting download...", false)
                val updatesDir = File(cacheDir, "updates").apply { mkdirs() }
                val partFile = File(updatesDir, "${UpdateFileProvider.APK_FILE_NAME}.part")
                val finalFile = File(updatesDir, UpdateFileProvider.APK_FILE_NAME)
                if (partFile.exists()) partFile.delete()

                var currentUrl = url
                var conn: HttpURLConnection? = null
                for (hop in 0..5) {
                    val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15000
                        readTimeout = 30000
                        instanceFollowRedirects = false
                        setRequestProperty("User-Agent", "Bilvro-Android")
                    }
                    val code = c.responseCode
                    if (code in 300..399) {
                        val loc = c.getHeaderField("Location")
                        c.disconnect()
                        if (loc.isNullOrBlank()) throw IllegalStateException("Empty redirect location")
                        currentUrl = URL(URL(currentUrl), loc).toString()
                        continue
                    }
                    if (code !in 200..299) {
                        c.disconnect()
                        throw IllegalStateException("Download server returned HTTP $code")
                    }
                    conn = c
                    break
                }
                val activeConn = conn ?: throw IllegalStateException("Too many redirects")
                val totalBytes = activeConn.contentLengthLong
                var downloaded = 0L
                var lastReportedPct = -1
                val buf = ByteArray(64 * 1024)
                activeConn.inputStream.use { input ->
                    partFile.outputStream().use { output ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            downloaded += n
                            if (totalBytes > 0) {
                                val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99)
                                if (pct != lastReportedPct) {
                                    lastReportedPct = pct
                                    val mb = downloaded / (1024.0 * 1024.0)
                                    val totMb = totalBytes / (1024.0 * 1024.0)
                                    nativeOnUpdateProgress(
                                        pct,
                                        String.format("Downloading update… %.1f / %.1f MB", mb, totMb),
                                        false
                                    )
                                }
                            }
                        }
                    }
                }
                activeConn.disconnect()

                if (downloaded <= 0L) {
                    throw IllegalStateException("Downloaded file was empty")
                }
                if (expectedBlake3.isNotBlank()) {
                    nativeOnUpdateProgress(99, "Verifying update…", false)
                    if (!nativeVerifyUpdateFile(partFile.absolutePath, expectedBlake3)) {
                        partFile.delete()
                        throw IllegalStateException("Integrity check failed — please try again")
                    }
                }
                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                nativeOnUpdateProgress(100, "Opening installer…", true)
                runOnUiThread { launchUpdateInstaller() }
            } catch (e: Exception) {
                Log.w("Bilvro", "Update download failed: ${e.message}")
                nativeOnUpdateProgress(0, "Update failed: ${e.message ?: "network error"}", true)
            }
        }.start()
    }

    private fun launchUpdateInstaller() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
                pendingInstallAfterPermission = true
                nativeOnStatusMessage("Turn on \"Allow from this source\" once to install the update.")
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(permIntent)
                return
            }
            val apkUri = UpdateFileProvider.apkUri()
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(installIntent)
        } catch (e: Exception) {
            Log.w("Bilvro", "Failed to launch installer: ${e.message}")
            nativeOnStatusMessage("Could not open installer: ${e.message}")
        }
    }

    @Suppress("unused")
    fun setKeepScreenOn(enabled: Boolean) {
        runOnUiThread {
            if (enabled) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    private fun acquireMulticastLock() {
        if (multicastLock == null) {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("bilvro_mdns")?.apply {
                setReferenceCounted(false)
            }
        }
        multicastLock?.let { if (!it.isHeld) it.acquire() }
    }

    private fun releaseMulticastLock() {
        multicastLock?.let { if (it.isHeld) it.release() }
    }

    companion object {
        init {
            // Register libbilvro_android.so with the Java classloader so Kotlin `external fun`
            // callbacks (nativeOnPickedPaths, nativeOnDestFolderChanged) resolve cleanly.
            // NativeActivity's internal dlopen() does not register libraries for JNI lookup.
            System.loadLibrary("bilvro_android")
        }

        private const val REQ_PICK_FILES = 2001
        private const val REQ_PICK_FOLDER = 2002
        private const val REQ_PICK_DEST = 2003
        private const val NOTIFY_CHANNEL_ID = "bilvro_alerts"
        private const val PREFS_NAME = "bilvro_prefs"
        private const val KEY_DEST_TREE_URI = "dest_tree_uri"
        private const val KEY_ASKED_ALL_FILES = "asked_all_files"
    }
}
