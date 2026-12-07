package vn.hunghd.flutterdownloader

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Worker
import androidx.work.WorkerParameters
import io.flutter.FlutterInjector
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.engine.dart.DartExecutor
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.view.FlutterCallbackInformation
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.UnsupportedEncodingException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class DownloadWorker(context: Context, params: WorkerParameters) :
    Worker(context, params),
    MethodChannel.MethodCallHandler {
    private val charsetPattern = Pattern.compile("(?i)\\bcharset=\\s*\"?([^\\s;\"]*)")
    private val filenameStarPattern =
        Pattern.compile("(?i)\\bfilename\\*=([^']+)'([^']*)'\"?([^\"]+)\"?")
    private val filenamePattern = Pattern.compile("(?i)\\bfilename=\"?([^\"]+)\"?")
    private var dbHelper: TaskDbHelper? = null
    private var taskDao: TaskDao? = null
    private var showNotification = false
    private var clickToOpenDownloadedFile = false
    private var debug = false
    private var ignoreSsl = false
    private var lastProgress = 0
    private var primaryId = 0
    private var msgStarted: String? = null
    private var msgInProgress: String? = null
    private var msgCanceled: String? = null
    private var msgFailed: String? = null
    private var msgPaused: String? = null
    private var msgComplete: String? = null
    private var lastCallUpdateNotification: Long = 0
    private var step = 0
    private var saveInPublicStorage = false
    private var createdFilePath: String? = null
    private var createdPublicUri: Uri? = null
    private var resumedFilePath: String? = null
    private fun startBackgroundIsolate(context: Context) {
        ensureBackgroundIsolateStarted(context, inputData.getBoolean(ARG_DEBUG, debug))
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        handleBackgroundMethodCall(call, result)
    }

    override fun onStopped() {
        val context: Context = applicationContext
        dbHelper = TaskDbHelper.getInstance(context)
        taskDao = TaskDao(dbHelper!!)
        val url: String? = inputData.getString(ARG_URL)
        val filename: String? = inputData.getString(ARG_FILE_NAME)
        val task = taskDao?.loadTask(id.toString())
        if (task != null && task.status == DownloadStatus.ENQUEUED) {
            updateNotification(context, filename ?: url, DownloadStatus.CANCELED, -1, null, true)
            taskDao?.updateTask(id.toString(), DownloadStatus.CANCELED, lastProgress)
        }
    }

    override fun doWork(): Result {
        dbHelper = TaskDbHelper.getInstance(applicationContext)
        taskDao = TaskDao(dbHelper!!)
        val url: String =
            inputData.getString(ARG_URL) ?: throw IllegalArgumentException("Argument '$ARG_URL' should not be null")
        val filename: String? =
            inputData.getString(ARG_FILE_NAME) // ?: throw IllegalArgumentException("Argument '$ARG_FILE_NAME' should not be null")
        val savedDir: String = inputData.getString(ARG_SAVED_DIR)
            ?: throw IllegalArgumentException("Argument '$ARG_SAVED_DIR' should not be null")
        val headers: String = inputData.getString(ARG_HEADERS)
            ?: throw IllegalArgumentException("Argument '$ARG_HEADERS' should not be null")
        var isResume: Boolean = inputData.getBoolean(ARG_IS_RESUME, false)
        val timeout: Int = inputData.getInt(ARG_TIMEOUT, 15000)
        debug = inputData.getBoolean(ARG_DEBUG, false)
        step = inputData.getInt(ARG_STEP, 10)
        ignoreSsl = inputData.getBoolean(ARG_IGNORESSL, false)
        val res = applicationContext.resources
        msgStarted = res.getString(R.string.flutter_downloader_notification_started)
        msgInProgress = res.getString(R.string.flutter_downloader_notification_in_progress)
        msgCanceled = res.getString(R.string.flutter_downloader_notification_canceled)
        msgFailed = res.getString(R.string.flutter_downloader_notification_failed)
        msgPaused = res.getString(R.string.flutter_downloader_notification_paused)
        msgComplete = res.getString(R.string.flutter_downloader_notification_complete)
        val task = taskDao?.loadTask(id.toString())
        log(
            "DownloadWorker{url=$url,filename=$filename,savedDir=$savedDir,header=$headers,isResume=$isResume,status=" + (
                task?.status
                    ?: "GONE"
                )
        )

        // Task has been deleted or cancelled
        if (task == null || task.status == DownloadStatus.CANCELED) {
            return Result.success()
        }
        showNotification = inputData.getBoolean(ARG_SHOW_NOTIFICATION, false)
        clickToOpenDownloadedFile =
            inputData.getBoolean(ARG_OPEN_FILE_FROM_NOTIFICATION, false)
        saveInPublicStorage = inputData.getBoolean(ARG_SAVE_IN_PUBLIC_STORAGE, false)
        primaryId = task.primaryId
        setupNotification(applicationContext)
        val effectiveSavedDir = task.savedDir
        val effectiveFilename = task.filename ?: filename
        updateNotification(
            applicationContext,
            effectiveFilename ?: url,
            DownloadStatus.RUNNING,
            task.progress,
            null,
            false
        )

        // automatic resume for partial files. (if the workmanager unexpectedly quited in background)
        if (!isResume && task.status == DownloadStatus.RUNNING && task.progress > 0 && !effectiveFilename.isNullOrBlank()) {
            val saveFilePath = effectiveSavedDir + File.separator + effectiveFilename
            val partialFile = File(saveFilePath)
            if (partialFile.exists() && partialFile.length() > 0L) {
                isResume = true
                log("exists file for $effectiveFilename automatic resuming...")
            }
        }
        taskDao?.updateTask(id.toString(), DownloadStatus.RUNNING, task.progress)

        return try {
            downloadFile(applicationContext, url, effectiveSavedDir, effectiveFilename, headers, isResume, timeout)
            cleanUp()
            dbHelper = null
            taskDao = null
            Result.success()
        } catch (e: Exception) {
            logError("Download worker failed: ${e.message ?: e.javaClass.simpleName}")
            updateNotification(applicationContext, effectiveFilename ?: url, DownloadStatus.FAILED, -1, null, true)
            taskDao?.updateTask(id.toString(), DownloadStatus.FAILED, lastProgress)
            e.printStackTrace()
            dbHelper = null
            taskDao = null
            Result.failure()
        }
    }

    private fun setupHeaders(conn: HttpURLConnection, headers: String) {
        if (headers.isNotEmpty()) {
            log("Headers = $headers")
            try {
                val json = JSONObject(headers)
                val it: Iterator<String> = json.keys()
                while (it.hasNext()) {
                    val key = it.next()
                    conn.setRequestProperty(key, json.getString(key))
                }
                conn.doInput = true
            } catch (e: JSONException) {
                e.printStackTrace()
            }
        }
    }

    private fun setupPartialDownloadedDataHeader(
        conn: HttpURLConnection,
        filename: String?,
        savedDir: String
    ): Long {
        if (filename.isNullOrBlank()) {
            return 0L
        }
        val saveFilePath = savedDir + File.separator + filename
        val partialFile = File(saveFilePath)
        val downloadedBytes: Long = partialFile.length()
        log("Resume download: Range: bytes=$downloadedBytes-")
        conn.setRequestProperty("Accept-Encoding", "identity")
        conn.setRequestProperty("Range", "bytes=$downloadedBytes-")
        conn.doInput = true
        return downloadedBytes
    }

    private fun downloadFile(
        context: Context,
        fileURL: String,
        savedDir: String,
        filename: String?,
        headers: String,
        isResume: Boolean,
        timeout: Int
    ) {
        var actualFilename = filename
        val actualSavedDir = savedDir
        var url = fileURL
        var resourceUrl: URL
        var base: URL?
        var next: URL
        val visited: MutableMap<String, Int>
        var httpConn: HttpURLConnection? = null
        var inputStream: InputStream? = null
        var outputStream: OutputStream? = null
        var location: String
        var downloadedBytes: Long = 0
        var responseCode: Int
        var times: Int
        visited = HashMap()
        try {
            val task = taskDao?.loadTask(id.toString())
            if (task != null) {
                lastProgress = task.progress
            }

            // handle redirection logic
            while (true) {
                if (!visited.containsKey(url)) {
                    times = 1
                    visited[url] = times
                } else {
                    times = (visited[url] ?: 0) + 1
                }
                if (times > 3) throw IOException("Stuck in redirect loop")
                resourceUrl = URL(url)
                httpConn = if (ignoreSsl) {
                    trustAllHosts()
                    if (resourceUrl.protocol.lowercase(Locale.US) == "https") {
                        val https: HttpsURLConnection =
                            resourceUrl.openConnection() as HttpsURLConnection
                        https.hostnameVerifier = DO_NOT_VERIFY
                        https
                    } else {
                        resourceUrl.openConnection() as HttpURLConnection
                    }
                } else {
                    if (resourceUrl.protocol.lowercase(Locale.US) == "https") {
                        resourceUrl.openConnection() as HttpsURLConnection
                    } else {
                        resourceUrl.openConnection() as HttpURLConnection
                    }
                }
                log("Open connection to $url")
                httpConn.connectTimeout = timeout
                httpConn.readTimeout = timeout
                httpConn.instanceFollowRedirects = false // Make the logic below easier to detect redirections
                httpConn.setRequestProperty("User-Agent", "Mozilla/5.0...")

                // setup request headers if it is set
                setupHeaders(httpConn, headers)
                // try to continue downloading a file from its partial downloaded data.
                if (isResume) {
                    if (!actualFilename.isNullOrBlank()) {
                        resumedFilePath = actualSavedDir + File.separator + actualFilename
                    }
                    downloadedBytes = setupPartialDownloadedDataHeader(httpConn, actualFilename, actualSavedDir)
                }
                responseCode = httpConn.responseCode
                when (responseCode) {
                    HttpURLConnection.HTTP_MOVED_PERM,
                    HttpURLConnection.HTTP_SEE_OTHER,
                    HttpURLConnection.HTTP_MOVED_TEMP,
                    307,
                    308 -> {
                        log("Response with redirection code")
                        location = httpConn.getHeaderField("Location")
                        log("Location = $location")
                        base = URL(url)
                        next = URL(base, location) // Deal with relative URLs
                        url = next.toExternalForm()
                        log("New url: $url")
                        continue
                    }
                }
                break
            }
            if (httpConn == null) {
                throw IOException("Failed to establish HTTP connection")
            }
            httpConn.connect()
            val contentType: String?
            if ((responseCode == HttpURLConnection.HTTP_OK || isResume && responseCode == HttpURLConnection.HTTP_PARTIAL) && !isStopped) {
                contentType = httpConn.contentType
                val contentLength: Long =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) httpConn.contentLengthLong else httpConn.contentLength.toLong()
                if (contentType != null) {
                    log("Content-Type = $contentType")
                }
                log("Content-Length = $contentLength")
                val charset = getCharsetFromContentType(contentType)
                log("Charset = $charset")
                if (!isResume) {
                    // try to extract filename from HTTP headers if it is not given by user
                    if (actualFilename == null) {
                        val disposition: String? = httpConn.getHeaderField("Content-Disposition")
                        log("Content-Disposition = $disposition")
                        if (!disposition.isNullOrEmpty()) {
                            val name = getFileNameFromContentDisposition(disposition, charset)
                            actualFilename = toSingleFileName(name)
                        }
                        if (actualFilename.isNullOrEmpty()) {
                            actualFilename = url.substring(url.lastIndexOf("/") + 1)
                            try {
                                actualFilename = URLDecoder.decode(actualFilename, "UTF-8")
                            } catch (e: IllegalArgumentException) {
                                /* ok, just let filename be not encoded */
                                e.printStackTrace()
                            }
                            actualFilename = toSingleFileName(actualFilename)
                        }
                    }
                }

                // opens input stream from the HTTP connection
                inputStream = httpConn.inputStream
                val savedFilePath: String?
                var resolvedSavedDir: String? = null
                // opens an output stream to save into file
                // there are two case:
                if (isResume) {
                    // 1. continue downloading (append data to partial downloaded file)
                    savedFilePath = actualSavedDir + File.separator + actualFilename
                    resumedFilePath = savedFilePath
                    outputStream = FileOutputStream(savedFilePath, true)
                } else {
                    // 2. new download, create new file
                    val candidateFilename = actualFilename
                    if (candidateFilename.isNullOrBlank()) {
                        throw IOException("Cannot determine filename for download")
                    }
                    // there are two case according to Android SDK version and save path
                    // From Android 11 onwards, file is only downloaded to app-specific directory (internal storage)
                    // or public shared download directory (external storage).
                    // The second option will ignore `savedDir` parameter.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && saveInPublicStorage) {
                        val created = createUniqueFileInPublicDownloadsDir(candidateFilename, contentType)
                        createdPublicUri = created.uri
                        try {
                            outputStream = context.contentResolver.openOutputStream(created.uri, "w")
                                ?: throw IOException(
                                    "Failed to open output stream for public download '${created.insertedDisplayName}'"
                                )
                        } catch (e: IOException) {
                            deletePublicUriQuietly(created.uri)
                            createdPublicUri = null
                            throw IOException(
                                "Failed to open output stream for public download '${created.insertedDisplayName}': ${e.message}",
                                e
                            )
                        } catch (e: SecurityException) {
                            deletePublicUriQuietly(created.uri)
                            createdPublicUri = null
                            throw e
                        }
                        val resolvedInfo = resolvePublicDownloadInfo(created.uri)
                        actualFilename = resolvedInfo.filename ?: created.insertedDisplayName
                        resolvedSavedDir = resolvedInfo.savedDir
                        savedFilePath = resolvedInfo.filePath
                        createdFilePath = savedFilePath
                    } else {
                        val file = createUniqueFileInAppSpecificDir(candidateFilename, actualSavedDir)
                        try {
                            outputStream = FileOutputStream(file, false)
                        } catch (e: IOException) {
                            deleteFileQuietly(file)
                            throw IOException("Failed to open output stream for '${file.path}': ${e.message}", e)
                        } catch (e: SecurityException) {
                            deleteFileQuietly(file)
                            throw e
                        }
                        actualFilename = file.name
                        resolvedSavedDir = file.parent ?: actualSavedDir
                        savedFilePath = file.path
                        createdFilePath = savedFilePath
                    }
                }
                log("fileName = $actualFilename")
                taskDao?.updateTask(id.toString(), actualFilename, resolvedSavedDir, contentType)
                var count = downloadedBytes
                var bytesRead: Int
                val buffer = ByteArray(BUFFER_SIZE)
                // using isStopped to monitor canceling task
                val totalLength = contentLength + downloadedBytes
                while (inputStream.read(buffer).also { bytesRead = it } != -1 && !isStopped) {
                    count += bytesRead.toLong()
                    val progress = if (totalLength > 0L) (count * 100 / totalLength).toInt() else lastProgress
                    outputStream?.write(buffer, 0, bytesRead)
                    if ((lastProgress == 0 || progress > lastProgress + step || progress == 100) &&
                        progress != lastProgress
                    ) {
                        lastProgress = progress

                        // This line possibly causes system overloaded because of accessing to DB too many ?!!!
                        // but commenting this line causes tasks loaded from DB missing current downloading progress,
                        // however, this missing data should be temporary and it will be updated as soon as
                        // a new bunch of data fetched and a notification sent
                        taskDao?.updateTask(id.toString(), DownloadStatus.RUNNING, progress)
                        updateNotification(
                            context,
                            actualFilename,
                            DownloadStatus.RUNNING,
                            progress,
                            null,
                            false
                        )
                    }
                }
                val loadedTask = taskDao?.loadTask(id.toString())
                val isResumable = loadedTask?.resumable == true
                val progress = if (isStopped && isResumable) lastProgress else 100
                val status =
                    if (isStopped) if (isResumable) DownloadStatus.PAUSED else DownloadStatus.CANCELED else DownloadStatus.COMPLETE
                val storage: Int = ContextCompat.checkSelfPermission(
                    applicationContext,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
                var pendingIntent: PendingIntent? = null
                if (status == DownloadStatus.COMPLETE) {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                        if (savedFilePath != null && isImageOrVideoFile(contentType) && isExternalStoragePath(savedFilePath)) {
                            addImageOrVideoToGallery(
                                actualFilename,
                                savedFilePath,
                                getContentTypeWithoutCharset(contentType)
                            )
                        }
                    }
                    if (clickToOpenDownloadedFile && savedFilePath != null &&
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q || storage == PackageManager.PERMISSION_GRANTED)
                    ) {
                        val intent = try {
                            IntentUtils.validatedFileIntent(
                                applicationContext,
                                savedFilePath,
                                contentType
                            )
                        } catch (e: IllegalArgumentException) {
                            log("Cannot create open-file intent for $savedFilePath: ${e.message}")
                            null
                        }
                        if (intent != null) {
                            log("Setting an intent to open the file $savedFilePath")
                            val flags: Int =
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE else PendingIntent.FLAG_CANCEL_CURRENT
                            pendingIntent =
                                PendingIntent.getActivity(applicationContext, 0, intent, flags)
                        } else {
                            log("There's no application that can open the file $savedFilePath")
                        }
                    }
                }
                taskDao?.updateTask(id.toString(), status, progress)
                updateNotification(context, actualFilename, status, progress, pendingIntent, true)
                log(if (isStopped) "Download canceled" else "File downloaded")
            } else {
                val loadedTask = taskDao?.loadTask(id.toString())
                val isResumable = loadedTask?.resumable == true
                val status =
                    if (isStopped) if (isResumable) DownloadStatus.PAUSED else DownloadStatus.CANCELED else DownloadStatus.FAILED
                taskDao?.updateTask(id.toString(), status, lastProgress)
                updateNotification(context, actualFilename ?: fileURL, status, -1, null, true)
                log(if (isStopped) "Download canceled" else "Server replied HTTP code: $responseCode")
            }
        } catch (e: IOException) {
            markDownloadFailed(
                context,
                actualFilename ?: fileURL,
                "Download failed due to I/O error: ${e.message ?: e.javaClass.simpleName}",
                e
            )
        } catch (e: SecurityException) {
            markDownloadFailed(
                context,
                actualFilename ?: fileURL,
                "Download failed due to storage permission error: ${e.message ?: e.javaClass.simpleName}",
                e
            )
        } finally {
            if (outputStream != null) {
                try {
                    outputStream.flush()
                } catch (e: IOException) {
                    e.printStackTrace()
                }
                try {
                    outputStream.close()
                } catch (e: IOException) {
                    e.printStackTrace()
                }
            }
            if (inputStream != null) {
                try {
                    inputStream.close()
                } catch (e: IOException) {
                    e.printStackTrace()
                }
            }
            httpConn?.disconnect()
        }
    }

    private fun markDownloadFailed(
        context: Context,
        title: String,
        errorMessage: String,
        e: Exception
    ) {
        logError(errorMessage)
        taskDao?.updateTask(id.toString(), DownloadStatus.FAILED, lastProgress)
        updateNotification(context, title, DownloadStatus.FAILED, -1, null, true)
        e.printStackTrace()
    }

    private fun buildCandidateFileName(filename: String, attempt: Int): String {
        if (attempt <= 0) {
            return filename
        }
        val dotIndex = filename.lastIndexOf('.')
        return if (dotIndex > 0 && dotIndex < filename.length - 1) {
            val baseName = filename.substring(0, dotIndex)
            val extension = filename.substring(dotIndex)
            "$baseName ($attempt)$extension"
        } else {
            "$filename ($attempt)"
        }
    }

    /**
     * Create a non-conflicting file using java.io API
     */
    private fun createUniqueFileInAppSpecificDir(filename: String, savedDir: String): File {
        synchronized(fileCreationLock) {
            val dir = File(savedDir)
            if (!dir.exists() && !dir.mkdirs()) {
                val message = "Failed to create destination directory: $savedDir"
                logError(message)
                throw IOException(message)
            }
            if (!dir.isDirectory) {
                val message = "Destination path is not a directory: $savedDir"
                logError(message)
                throw IOException(message)
            }
            for (attempt in 0..MAX_FILE_CONFLICT_ATTEMPTS) {
                val candidateName = buildCandidateFileName(filename, attempt)
                val newFile = File(dir, candidateName)
                if (newFile.exists()) {
                    continue
                }
                try {
                    if (newFile.createNewFile()) {
                        return newFile
                    }
                } catch (e: IOException) {
                    logError("Create file using java.io API failed for '${newFile.path}': ${e.message}")
                    throw IOException("Create file failed for '${newFile.path}': ${e.message}", e)
                } catch (e: SecurityException) {
                    logError("Permission denied creating file '${newFile.path}': ${e.message}")
                    throw e
                }
            }
            val message = "Exceeded maximum filename conflict attempts ($MAX_FILE_CONFLICT_ATTEMPTS) for '$filename' in '$savedDir'"
            logError(message)
            throw IOException(message)
        }
    }

    private data class CreatedPublicDownload(
        val uri: Uri,
        val insertedDisplayName: String
    )

    private data class PublicDownloadInfo(
        val filename: String?,
        val savedDir: String?,
        val filePath: String?
    )

    /**
     * Create a non-conflicting file inside the Download folder using MediaStore API
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun createUniqueFileInPublicDownloadsDir(
        filename: String,
        mimeType: String?
    ): CreatedPublicDownload {
        if (Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED) {
            val message = "Public storage is not mounted"
            logError(message)
            throw IOException(message)
        }
        val collection: Uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val contentResolver = applicationContext.contentResolver
        val cleanMimeType = getContentTypeWithoutCharset(mimeType)
        synchronized(fileCreationLock) {
            var insertFailures = 0
            for (attempt in 0..MAX_FILE_CONFLICT_ATTEMPTS) {
                val candidateName = buildCandidateFileName(filename, attempt)
                if (publicDownloadNameExists(candidateName)) {
                    continue
                }
                val values = ContentValues()
                values.put(MediaStore.Downloads.DISPLAY_NAME, candidateName)
                if (!cleanMimeType.isNullOrBlank()) {
                    values.put(MediaStore.Downloads.MIME_TYPE, cleanMimeType)
                }
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                try {
                    val uri = contentResolver.insert(collection, values)
                    if (uri != null) {
                        return CreatedPublicDownload(uri, candidateName)
                    }
                    insertFailures++
                    if (insertFailures >= 3) {
                        val message = "MediaStore returned null when creating '$candidateName' in public Downloads"
                        logError(message)
                        throw IOException(message)
                    }
                } catch (e: SecurityException) {
                    logError("Permission denied creating '$candidateName' via MediaStore API: ${e.message}")
                    throw e
                } catch (e: Exception) {
                    insertFailures++
                    if (insertFailures >= 3) {
                        logError("Create file '$candidateName' using MediaStore API failed: ${e.message}")
                        throw IOException("Create file '$candidateName' using MediaStore API failed: ${e.message}", e)
                    }
                }
            }
            val message = "Exceeded maximum filename conflict attempts ($MAX_FILE_CONFLICT_ATTEMPTS) for '$filename' in public Downloads"
            logError(message)
            throw IOException(message)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun publicDownloadNameExists(filename: String): Boolean {
        val projection = arrayOf(MediaStore.Downloads._ID)
        val selection =
            "${MediaStore.Downloads.DISPLAY_NAME} = ? AND (${MediaStore.Downloads.RELATIVE_PATH} = ? OR ${MediaStore.Downloads.RELATIVE_PATH} = ? OR ${MediaStore.Downloads.RELATIVE_PATH} IS NULL)"
        val selectionArgs = arrayOf(
            filename,
            Environment.DIRECTORY_DOWNLOADS,
            "${Environment.DIRECTORY_DOWNLOADS}/"
        )
        try {
            applicationContext.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null
            )?.use { cursor ->
                return cursor.moveToFirst()
            }
        } catch (e: Exception) {
            logError("Query public Downloads failed for '$filename': ${e.message}")
        }
        return false
    }

    /**
     * Resolve the actual display name, parent directory, and path for a MediaStore entry
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun resolvePublicDownloadInfo(uri: Uri): PublicDownloadInfo {
        var resolvedName: String? = null
        var resolvedPath: String? = null
        try {
            applicationContext.contentResolver.query(
                uri,
                arrayOf(MediaStore.Files.FileColumns.DATA, MediaStore.Downloads.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val dataIndex = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)
                    if (dataIndex != -1) {
                        val dataPath = cursor.getString(dataIndex)
                        if (!dataPath.isNullOrBlank()) {
                            resolvedPath = dataPath
                        }
                    }
                    val nameIndex = cursor.getColumnIndex(MediaStore.Downloads.DISPLAY_NAME)
                    if (nameIndex != -1) {
                        val displayName = cursor.getString(nameIndex)
                        if (!displayName.isNullOrBlank()) {
                            resolvedName = displayName
                        }
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            logError("Get path and filename for MediaStore URI failed: ${e.message}")
        }
        val resolvedDir = resolvedPath?.let { File(it).parent }
        return PublicDownloadInfo(resolvedName, resolvedDir, resolvedPath)
    }

    private fun deleteFileQuietly(file: File): Boolean {
        return try {
            file.exists() && file.delete()
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    private fun deletePublicUriQuietly(uri: Uri) {
        try {
            applicationContext.contentResolver.delete(uri, null, null)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun cleanUp() {
        val task = taskDao?.loadTask(id.toString())
        if (task != null && task.status != DownloadStatus.COMPLETE && !task.resumable) {
            val publicUriToDelete = createdPublicUri
            if (publicUriToDelete != null) {
                deletePublicUriQuietly(publicUriToDelete)
            }
            val pathToDelete = createdFilePath ?: resumedFilePath
            if (!pathToDelete.isNullOrBlank()) {
                deleteFileQuietly(File(pathToDelete))
            }
        }
    }

    private val notificationIconRes: Int
        get() {
            try {
                val applicationInfo: ApplicationInfo = applicationContext.packageManager
                    .getApplicationInfo(
                        applicationContext.packageName,
                        PackageManager.GET_META_DATA
                    )
                val appIconResId: Int = applicationInfo.icon
                return applicationInfo.metaData?.getInt(
                    "vn.hunghd.flutterdownloader.NOTIFICATION_ICON",
                    appIconResId
                ) ?: appIconResId
            } catch (e: PackageManager.NameNotFoundException) {
                e.printStackTrace()
            }
            return 0
        }

    private fun setupNotification(context: Context) {
        if (!showNotification) return
        // Make a channel if necessary
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Create the NotificationChannel
            val res = applicationContext.resources
            val channelName: String = res.getString(R.string.flutter_downloader_notification_channel_name)
            val channelDescription: String = res.getString(R.string.flutter_downloader_notification_channel_description)
            val importance: Int = NotificationManager.IMPORTANCE_LOW
            val channel = NotificationChannel(CHANNEL_ID, channelName, importance)
            channel.description = channelDescription
            channel.setSound(null, null)

            // Add the channel
            val notificationManager: NotificationManagerCompat = NotificationManagerCompat.from(context)
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun updateNotification(
        context: Context,
        title: String?,
        status: DownloadStatus,
        progress: Int,
        intent: PendingIntent?,
        finalize: Boolean
    ) {
        sendUpdateProcessEvent(status, progress)

        // Show the notification
        if (showNotification) {
            // Create the notification
            val builder = NotificationCompat.Builder(context, CHANNEL_ID).setContentTitle(title)
                .setContentIntent(intent)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
            when (status) {
                DownloadStatus.RUNNING -> {
                    if (progress <= 0) {
                        builder.setContentText(msgStarted)
                            .setProgress(0, 0, false)
                        builder.setOngoing(false)
                            .setSmallIcon(notificationIconRes)
                    } else if (progress < 100) {
                        builder.setContentText(msgInProgress)
                            .setProgress(100, progress, false)
                        builder.setOngoing(true)
                            .setSmallIcon(android.R.drawable.stat_sys_download)
                    } else {
                        builder.setContentText(msgComplete).setProgress(0, 0, false)
                        builder.setOngoing(false)
                            .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    }
                }

                DownloadStatus.CANCELED -> {
                    builder.setContentText(msgCanceled).setProgress(0, 0, false)
                    builder.setOngoing(false)
                        .setSmallIcon(android.R.drawable.stat_sys_download_done)
                }

                DownloadStatus.FAILED -> {
                    builder.setContentText(msgFailed).setProgress(0, 0, false)
                    builder.setOngoing(false)
                        .setSmallIcon(android.R.drawable.stat_sys_download_done)
                }

                DownloadStatus.PAUSED -> {
                    builder.setContentText(msgPaused).setProgress(0, 0, false)
                    builder.setOngoing(false)
                        .setSmallIcon(android.R.drawable.stat_sys_download_done)
                }

                DownloadStatus.COMPLETE -> {
                    builder.setContentText(msgComplete).setProgress(0, 0, false)
                    builder.setOngoing(false)
                        .setSmallIcon(android.R.drawable.stat_sys_download_done)
                }

                else -> {
                    builder.setProgress(0, 0, false)
                    builder.setOngoing(false).setSmallIcon(notificationIconRes)
                }
            }

            // Note: Android applies a rate limit when updating a notification.
            // If you post updates to a notification too frequently (many in less than one second),
            // the system might drop some updates. (https://developer.android.com/training/notify-user/build-notification#Updating)
            //
            // If this is progress update, it's not much important if it is dropped because there're still incoming updates later
            // If this is the final update, it must be success otherwise the notification will be stuck at the processing state
            // In order to ensure the final one is success, we check and sleep a second if need.
            if (System.currentTimeMillis() - lastCallUpdateNotification < 1000) {
                if (finalize) {
                    log("Update too frequently!!!!, but it is the final update, we should sleep a second to ensure the update call can be processed")
                    try {
                        Thread.sleep(1000)
                    } catch (e: InterruptedException) {
                        e.printStackTrace()
                    }
                } else {
                    log("Update too frequently!!!!, this should be dropped")
                    return
                }
            }
            log("Update notification: {notificationId: $primaryId, title: $title, status: $status, progress: $progress}")
            try {
                NotificationManagerCompat.from(context).notify(primaryId, builder.build())
            } catch (e: SecurityException) {
                logError("Notification permission missing: ${e.message ?: e.javaClass.simpleName}")
            } catch (e: RuntimeException) {
                logError("Failed to post notification: ${e.message ?: e.javaClass.simpleName}")
            }
            lastCallUpdateNotification = System.currentTimeMillis()
        }
    }

    private fun sendUpdateProcessEvent(status: DownloadStatus, progress: Int) {
        var callbackHandle: Long = inputData.getLong(ARG_CALLBACK_HANDLE, 0)
        if (callbackHandle == 0L) {
            val pref = applicationContext.getSharedPreferences(
                FlutterDownloaderPlugin.SHARED_PREFERENCES_KEY,
                Context.MODE_PRIVATE
            )
            callbackHandle = pref.getLong(FlutterDownloaderPlugin.CALLBACK_HANDLE_KEY, 0)
        }
        if (callbackHandle == 0L) {
            log("No callback handle registered; skipping callback event for task $id")
            return
        }
        val args: MutableList<Any> = ArrayList()
        args.add(callbackHandle)
        args.add(id.toString())
        args.add(status.ordinal)
        args.add(progress)
        synchronized(isolateStarted) {
            if (!isolateStarted.get() || backgroundChannel == null) {
                isolateQueue.add(args)
                if (backgroundFlutterEngine == null) {
                    val isDebug = debug
                    Handler(applicationContext.mainLooper).post {
                        ensureBackgroundIsolateStarted(applicationContext, isDebug)
                    }
                }
            } else {
                Handler(applicationContext.mainLooper).post {
                    val channel = synchronized(isolateStarted) { backgroundChannel }
                    if (channel != null) {
                        try {
                            channel.invokeMethod("", args)
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                }
            }
        }
    }

    private fun getCharsetFromContentType(contentType: String?): String? {
        if (contentType == null) return null
        val m = charsetPattern.matcher(contentType)
        return if (m.find()) {
            m.group(1)?.trim { it <= ' ' }?.uppercase(Locale.US)
        } else {
            null
        }
    }

    /**
     * Reduce a name that came from the server to a single path component.
     *
     * Both the Content-Disposition header and the URL that produces the fallback name are
     * controlled by whoever answers the request, so the name they yield must not be able to
     * point outside `savedDir`. Returns an empty string when nothing usable is left, which
     * makes the caller move on to the next source of a name.
     */
    private fun toSingleFileName(filename: String?): String? {
        if (filename == null) return null
        val name = filename.substringAfterLast('/')
        return if (name == "." || name == "..") "" else name
    }

    @Throws(UnsupportedEncodingException::class)
    private fun getFileNameFromContentDisposition(
        disposition: String?,
        contentCharset: String?
    ): String? {
        if (disposition == null) return null
        var name: String? = null
        var charset = contentCharset

        // first, match plain filename, and then replace it with star filename, to follow the spec
        val plainMatcher = filenamePattern.matcher(disposition)
        if (plainMatcher.find()) name = plainMatcher.group(1)
        val starMatcher = filenameStarPattern.matcher(disposition)
        if (starMatcher.find()) {
            name = starMatcher.group(3)
            charset = starMatcher.group(1)?.uppercase(Locale.US)
        }
        return if (name == null) {
            null
        } else {
            URLDecoder.decode(
                name,
                charset ?: "ISO-8859-1"
            )
        }
    }

    private fun getContentTypeWithoutCharset(contentType: String?): String? {
        return contentType?.split(";")?.toTypedArray()?.get(0)?.trim { it <= ' ' }
    }

    private fun isImageOrVideoFile(contentType: String?): Boolean {
        val newContentType = getContentTypeWithoutCharset(contentType)
        return newContentType != null && (newContentType.startsWith("image/") || newContentType.startsWith("video"))
    }

    private fun isExternalStoragePath(filePath: String?): Boolean {
        val externalStorageDir: File = Environment.getExternalStorageDirectory()
        return filePath != null && filePath.startsWith(
            externalStorageDir.path
        )
    }

    private fun addImageOrVideoToGallery(
        fileName: String?,
        filePath: String?,
        contentType: String?
    ) {
        if (contentType != null && filePath != null && fileName != null) {
            if (contentType.startsWith("image/")) {
                val values = ContentValues()
                values.put(MediaStore.Images.Media.TITLE, fileName)
                values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                values.put(MediaStore.Images.Media.DESCRIPTION, "")
                values.put(MediaStore.Images.Media.MIME_TYPE, contentType)
                values.put(MediaStore.Images.Media.DATE_ADDED, System.currentTimeMillis())
                values.put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
                values.put(MediaStore.Images.Media.DATA, filePath)
                log("insert $values to MediaStore")
                val contentResolver = applicationContext.contentResolver
                contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            } else if (contentType.startsWith("video")) {
                val values = ContentValues()
                values.put(MediaStore.Video.Media.TITLE, fileName)
                values.put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                values.put(MediaStore.Video.Media.DESCRIPTION, "")
                values.put(MediaStore.Video.Media.MIME_TYPE, contentType)
                values.put(MediaStore.Video.Media.DATE_ADDED, System.currentTimeMillis())
                values.put(MediaStore.Video.Media.DATE_TAKEN, System.currentTimeMillis())
                values.put(MediaStore.Video.Media.DATA, filePath)
                log("insert $values to MediaStore")
                val contentResolver = applicationContext.contentResolver
                contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            }
        }
    }

    private fun log(message: String) {
        if (debug) {
            Log.d(TAG, message)
        }
    }

    private fun logError(message: String) {
        if (debug) {
            Log.e(TAG, message)
        }
    }

    companion object {
        const val ARG_URL = "url"
        const val ARG_FILE_NAME = "file_name"
        const val ARG_SAVED_DIR = "saved_file"
        const val ARG_HEADERS = "headers"
        const val ARG_IS_RESUME = "is_resume"
        const val ARG_TIMEOUT = "timeout"
        const val ARG_SHOW_NOTIFICATION = "show_notification"
        const val ARG_OPEN_FILE_FROM_NOTIFICATION = "open_file_from_notification"
        const val ARG_CALLBACK_HANDLE = "callback_handle"
        const val ARG_DEBUG = "debug"
        const val ARG_STEP = "step"
        const val ARG_SAVE_IN_PUBLIC_STORAGE = "save_in_public_storage"
        const val ARG_IGNORESSL = "ignoreSsl"
        private val TAG = DownloadWorker::class.java.simpleName
        private const val BUFFER_SIZE = 4096
        private const val MAX_FILE_CONFLICT_ATTEMPTS = 1000
        private const val CHANNEL_ID = "FLUTTER_DOWNLOADER_NOTIFICATION"
        private val fileCreationLock = Any()
        private val isolateStarted = AtomicBoolean(false)
        private val isolateQueue = ArrayDeque<List<Any>>()
        private var backgroundFlutterEngine: FlutterEngine? = null
        private var backgroundChannel: MethodChannel? = null
        private val backgroundMethodCallHandler = MethodChannel.MethodCallHandler { call, result ->
            handleBackgroundMethodCall(call, result)
        }
        val DO_NOT_VERIFY = HostnameVerifier { _, _ -> true }

        private fun ensureBackgroundIsolateStarted(context: Context, debug: Boolean) {
            val appCtx = context.applicationContext ?: context
            synchronized(isolateStarted) {
                if (backgroundFlutterEngine != null) {
                    return
                }
                val pref: SharedPreferences = appCtx.getSharedPreferences(
                    FlutterDownloaderPlugin.SHARED_PREFERENCES_KEY,
                    Context.MODE_PRIVATE
                )
                val callbackHandle: Long = pref.getLong(
                    FlutterDownloaderPlugin.CALLBACK_DISPATCHER_HANDLE_KEY,
                    0
                )
                if (callbackHandle == 0L) {
                    if (debug) {
                        Log.d(TAG, "Fatal: failed to find callback dispatcher handle")
                    }
                    return
                }
                var engine: FlutterEngine? = null
                try {
                    engine = FlutterEngine(appCtx, null, false)

                    // We need to create an instance of `FlutterEngine` before looking up the
                    // callback. If we don't, the callback cache won't be initialized and the
                    // lookup will fail.
                    val flutterCallback: FlutterCallbackInformation? =
                        FlutterCallbackInformation.lookupCallbackInformation(callbackHandle)
                    if (flutterCallback == null) {
                        if (debug) {
                            Log.d(TAG, "Fatal: failed to find callback")
                        }
                        engine.destroy()
                        return
                    }
                    val appBundlePath: String =
                        FlutterInjector.instance().flutterLoader().findAppBundlePath()
                    val assets = appCtx.assets
                    val channel = MethodChannel(
                        engine.dartExecutor,
                        "vn.hunghd/downloader_background"
                    )
                    channel.setMethodCallHandler(backgroundMethodCallHandler)
                    backgroundFlutterEngine = engine
                    backgroundChannel = channel
                    engine.dartExecutor.executeDartCallback(
                        DartExecutor.DartCallback(
                            assets,
                            appBundlePath,
                            flutterCallback
                        )
                    )
                } catch (e: Exception) {
                    if (debug) {
                        Log.e(
                            TAG,
                            "Failed to start background isolate: ${e.message ?: e.javaClass.simpleName}"
                        )
                    }
                    backgroundFlutterEngine = null
                    backgroundChannel = null
                    isolateStarted.set(false)
                    try {
                        engine?.destroy()
                    } catch (destroyError: Exception) {
                        destroyError.printStackTrace()
                    }
                    e.printStackTrace()
                }
            }
        }

        private fun handleBackgroundMethodCall(call: MethodCall, result: MethodChannel.Result) {
            if (call.method == "didInitializeDispatcher") {
                val pendingEvents: List<List<Any>>
                val channel: MethodChannel?
                synchronized(isolateStarted) {
                    pendingEvents = ArrayList(isolateQueue)
                    isolateQueue.clear()
                    isolateStarted.set(true)
                    channel = backgroundChannel
                }
                for (event in pendingEvents) {
                    try {
                        channel?.invokeMethod("", event)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
                result.success(null)
            } else {
                result.notImplemented()
            }
        }

        /**
         * Trust every server - dont check for any certificate
         */
        private fun trustAllHosts() {
            val tag = "trustAllHosts"
            // Create a trust manager that does not validate certificate chains
            val trustManagers: Array<TrustManager> = arrayOf(
                @SuppressLint("CustomX509TrustManager")
                object : X509TrustManager {

                    override fun checkClientTrusted(
                        chain: Array<X509Certificate>,
                        authType: String
                    ) {
                        Log.i(tag, "checkClientTrusted")
                    }

                    override fun checkServerTrusted(
                        chain: Array<X509Certificate>,
                        authType: String
                    ) {
                        Log.i(tag, "checkServerTrusted")
                    }

                    override fun getAcceptedIssuers(): Array<out X509Certificate> = emptyArray()
                }
            )

            // Install the all-trusting trust manager
            try {
                val sslContent: SSLContext = SSLContext.getInstance("TLS")
                sslContent.init(null, trustManagers, SecureRandom())
                HttpsURLConnection.setDefaultSSLSocketFactory(sslContent.socketFactory)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    init {
        Handler(context.mainLooper).post { startBackgroundIsolate(context) }
    }
}
