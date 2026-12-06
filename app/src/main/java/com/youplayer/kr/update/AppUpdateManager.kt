package com.youplayer.kr.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.youplayer.kr.MainActivity
import com.youplayer.kr.R
import com.youplayer.kr.data.PreferenceManager
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * GitHub Releases 기반 인앱 덮어쓰기 자동 업데이트 매니저.
 * - 앱 시작 시 자동 확인(조용히 실패 무시) 및 설정 메뉴 수동 확인 지원
 * - 앱 내부 캐시(cacheDir/YouPlayer-update.apk) 1개 파일만 덮어쓰기 저장
 * - GitHub CDN 리다이렉트(301/302/303/307/308) 추적 + 취소 불가 진행률 다이얼로그
 * - Android 7.0+ FileProvider 및 Android 8.0+ 출처 불명 앱 설치 권한 처리
 */
class AppUpdateManager(
    private val activity: AppCompatActivity
) {
    data class ReleaseInfo(
        val versionName: String,
        val versionCode: Long?,
        val releaseNotes: String,
        val apkUrl: String,
        val apkFileName: String
    )

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var lastAutoCheckElapsedMs = 0L
    private var dismissedVersionThisSession: String? = null
    private var hasCheckedSurpriseThisSession = false
    private var isChecking = false
    private var pendingRelease: ReleaseInfo? = null
    private var progressDialog: AlertDialog? = null

    private val installPermissionLauncher: ActivityResultLauncher<Intent> =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val release = pendingRelease ?: return@registerForActivityResult
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || activity.packageManager.canRequestPackageInstalls()) {
                pendingRelease = null
                downloadAndInstallApk(release)
            } else {
                pendingRelease = null
                Toast.makeText(
                    activity,
                    "설치 권한이 허용되지 않아 업데이트를 취소했습니다.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

    fun checkForUpdatesOnce() {
        if (isChecking) return
        val now = SystemClock.elapsedRealtime()
        if (lastAutoCheckElapsedMs != 0L && (now - lastAutoCheckElapsedMs) < AUTO_CHECK_INTERVAL_MS) {
            return
        }
        lastAutoCheckElapsedMs = now
        runUpdateCheck(manual = false)
    }

    fun checkForUpdatesManually() {
        if (isChecking) return
        Toast.makeText(activity, "최신 버전을 확인하는 중...", Toast.LENGTH_SHORT).show()
        runUpdateCheck(manual = true)
    }

    fun checkSurpriseMessagesOnce(
        hasSeen: (String) -> Boolean,
        markSeen: (String) -> Unit
    ) {
        if (hasCheckedSurpriseThisSession) return
        hasCheckedSurpriseThisSession = true

        executor.execute {
            try {
                val url = "$SURPRISE_MESSAGES_URL?t=${System.currentTimeMillis()}"
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    useCaches = false
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("Cache-Control", "no-cache")
                    setRequestProperty("User-Agent", "YouPlayerKR-Android")
                }
                val bodyText = try {
                    if (conn.responseCode != HttpURLConnection.HTTP_OK) return@execute
                    conn.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    conn.disconnect()
                }
                val root = JSONObject(bodyText)
                val arr = root.optJSONArray("messages") ?: return@execute
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("id", "").trim()
                    val target = item.optString("target", "all").trim()
                    val title = item.optString("title", "💌 안내 메시지").trim().ifBlank { "💌 안내 메시지" }
                    val msgBody = item.optString("body", "").trim()
                    if (id.isBlank() || msgBody.isBlank()) continue
                    if (hasSeen(id)) continue

                    if (target.equals("all", ignoreCase = true)) {
                        mainHandler.post {
                            if (!activity.isFinishing && !activity.isDestroyed) {
                                markSeen(id)
                                AlertDialog.Builder(activity)
                                    .setTitle(title)
                                    .setMessage(msgBody)
                                    .setPositiveButton("확인", null)
                                    .show()
                            }
                        }
                        break
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "Surprise message check skipped: ${e.message}")
            }
        }
    }

    private fun runUpdateCheck(manual: Boolean) {
        isChecking = true
        executor.execute {
            try {
                val release = fetchLatestRelease()
                if (release != null && isNewerThanCurrent(activity, release)) {
                    showUpdateAvailableNotification(activity, release)
                    mainHandler.post {
                        isChecking = false
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            if (manual || dismissedVersionThisSession != release.versionName) {
                                showUpdateDialog(release)
                            }
                        }
                    }
                } else {
                    cancelUpdateNotification(activity)
                    mainHandler.post {
                        isChecking = false
                        if (manual && !activity.isFinishing && !activity.isDestroyed) {
                            val curVer = activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: ""
                            Toast.makeText(
                                activity,
                                "현재 최신 버전입니다 (v$curVer).",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "Update check skipped: ${e.message}")
                mainHandler.post {
                    isChecking = false
                    if (manual && !activity.isFinishing && !activity.isDestroyed) {
                        Toast.makeText(
                            activity,
                            "업데이트 확인에 실패했습니다. 네트워크를 확인해 주세요.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    private fun showUpdateDialog(release: ReleaseInfo) {
        val cleanedNotes = cleanReleaseNotes(release.releaseNotes)
        val notes = if (cleanedNotes.isNotBlank()) {
            val trimmed = cleanedNotes.take(450)
            if (cleanedNotes.length > 450) "$trimmed..." else trimmed
        } else {
            "안정성 및 성능이 개선된 새 버전이 출시되었습니다."
        }

        AlertDialog.Builder(activity)
            .setTitle("새 버전 업데이트 (v${release.versionName})")
            .setMessage(notes)
            .setPositiveButton("지금 업데이트") { _, _ ->
                cancelUpdateNotification(activity)
                startUpdateFlow(release)
            }
            .setNegativeButton("나중에") { _, _ ->
                dismissedVersionThisSession = release.versionName
            }
            .show()
    }

    private fun startUpdateFlow(release: ReleaseInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            pendingRelease = release
            AlertDialog.Builder(activity)
                .setTitle("앱 설치 권한 필요")
                .setMessage("업데이트를 설치하려면 '이 출처의 앱 허용' 권한을 켜야 합니다. 설정 화면으로 이동할까요?")
                .setPositiveButton("설정으로 이동") { _, _ ->
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")
                    )
                    installPermissionLauncher.launch(intent)
                }
                .setNegativeButton("취소") { _, _ ->
                    pendingRelease = null
                }
                .show()
            return
        }
        downloadAndInstallApk(release)
    }

    private fun downloadAndInstallApk(release: ReleaseInfo) {
        val density = activity.resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val tvStatus = TextView(activity).apply {
            text = "다운로드 준비 중... (0%)"
            setPadding(0, (12 * density).toInt(), 0, 0)
        }
        container.addView(progressBar)
        container.addView(tvStatus)

        progressDialog?.dismiss()
        progressDialog = AlertDialog.Builder(activity)
            .setTitle("업데이트 다운로드 중 (v${release.versionName})")
            .setView(container)
            .setCancelable(false)
            .show()

        executor.execute {
            val targetFile = File(activity.cacheDir, FIXED_CACHE_APK_NAME)
            val tempFile = File(activity.cacheDir, "$FIXED_CACHE_APK_NAME.tmp")
            try {
                if (tempFile.exists()) tempFile.delete()
                val conn = openFollowingRedirects(release.apkUrl)
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        throw IllegalStateException("HTTP $code")
                    }
                    val totalBytes = conn.contentLengthLong
                    var downloadedBytes = 0L
                    var lastPercent = -1

                    conn.inputStream.use { input ->
                        FileOutputStream(tempFile).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloadedBytes += read

                                if (totalBytes > 0) {
                                    val percent = ((downloadedBytes * 100) / totalBytes).toInt().coerceIn(0, 100)
                                    if (percent != lastPercent) {
                                        lastPercent = percent
                                        val mbDone = downloadedBytes / (1024f * 1024f)
                                        val mbTotal = totalBytes / (1024f * 1024f)
                                        mainHandler.post {
                                            progressBar.progress = percent
                                            tvStatus.text = String.format(
                                                "%.1f MB / %.1f MB (%d%%)",
                                                mbDone,
                                                mbTotal,
                                                percent
                                            )
                                        }
                                    }
                                }
                            }
                            output.flush()
                        }
                    }
                } finally {
                    conn.disconnect()
                }

                // 기존 캐시 APK 삭제 후 1개만 유지되도록 덮어쓰기
                if (targetFile.exists()) targetFile.delete()
                if (!tempFile.renameTo(targetFile)) {
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                }

                mainHandler.post {
                    progressDialog?.dismiss()
                    progressDialog = null
                    launchApkInstaller(targetFile)
                }
            } catch (e: Exception) {
                Log.e(TAG, "APK download failed", e)
                if (tempFile.exists()) tempFile.delete()
                mainHandler.post {
                    progressDialog?.dismiss()
                    progressDialog = null
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        Toast.makeText(
                            activity,
                            "업데이트 다운로드에 실패했습니다 (${e.message ?: "오류"}).",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    private fun openFollowingRedirects(initialUrl: String): HttpURLConnection {
        var currentUrl = initialUrl
        for (hop in 0 until 8) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = 10000
                readTimeout = 15000
                setRequestProperty("User-Agent", "YouPlayerKR-Android")
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 ||
                code == 308
            ) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirect without Location header")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
                continue
            }
            return conn
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun launchApkInstaller(apkFile: File) {
        try {
            val apkUri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(installIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch installer", e)
            Toast.makeText(activity, "설치 화면을 열 수 없습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    fun cleanup() {
        progressDialog?.dismiss()
        progressDialog = null
        executor.shutdownNow()
    }

    companion object {
        private const val TAG = "AppUpdateManager"
        private const val FIXED_CACHE_APK_NAME = "YouPlayer-update.apk"
        private const val AUTO_CHECK_INTERVAL_MS = 15 * 60 * 1000L
        private const val UPDATE_CHANNEL_ID = "youplayer_kr_update_channel"
        private const val UPDATE_NOTIFICATION_ID = 2027
        const val EXTRA_OPEN_UPDATE_CHECK = "extra_open_update_check"
        private const val GITHUB_LATEST_RELEASE_URL =
            "https://api.github.com/repos/alexander071234/youplayer-kr/releases/latest"
        private const val SURPRISE_MESSAGES_URL =
            "https://raw.githubusercontent.com/alexander071234/youplayer-kr/main/messages.json"

        fun fetchLatestRelease(): ReleaseInfo? {
            val conn = (URL(GITHUB_LATEST_RELEASE_URL).openConnection() as HttpURLConnection).apply {
                useCaches = false
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "YouPlayerKR-Android")
            }
            return try {
                if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                    Log.d(TAG, "GitHub release check HTTP ${conn.responseCode}")
                    null
                } else {
                    val bodyText = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(bodyText)
                    val tagName = json.optString("tag_name", "").trim()
                    val releaseBody = json.optString("body", "").trim()
                    val assets = json.optJSONArray("assets") ?: return null

                    var apkUrl = ""
                    var apkName = ""
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val name = asset.optString("name", "")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = asset.optString("browser_download_url", "")
                            apkName = name
                            break
                        }
                    }
                    if (apkUrl.isBlank()) return null

                    val parsedCode = extractVersionCode(releaseBody) ?: extractVersionCode(tagName)
                    ReleaseInfo(
                        versionName = tagName.removePrefix("v").removePrefix("V").ifBlank { apkName },
                        versionCode = parsedCode,
                        releaseNotes = releaseBody,
                        apkUrl = apkUrl,
                        apkFileName = apkName.ifBlank { FIXED_CACHE_APK_NAME }
                    )
                }
            } finally {
                conn.disconnect()
            }
        }

        fun isNewerThanCurrent(context: Context, release: ReleaseInfo): Boolean {
            val pkgInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            val currentCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pkgInfo.versionCode.toLong()
            }

            release.versionCode?.let { remoteCode ->
                return remoteCode > currentCode
            }

            val currentName = pkgInfo.versionName ?: "0.0.0"
            return compareSemVer(release.versionName, currentName) > 0
        }

        fun showUpdateAvailableNotification(context: Context, release: ReleaseInfo) {
            val prefs = PreferenceManager(context)
            if (prefs.lastNotifiedUpdateVersion == release.versionName) return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }

            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    UPDATE_CHANNEL_ID,
                    "앱 업데이트 알림",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "YouPlayer KR 새 버전 출시 알림"
                }
                nm.createNotificationChannel(channel)
            }

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_UPDATE_CHECK, true)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                UPDATE_NOTIFICATION_ID,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, UPDATE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_headphones)
                .setContentTitle("YouPlayer KR 새 업데이트 (v${release.versionName})")
                .setContentText("눌러서 최신 버전으로 바로 업데이트하세요.")
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()

            nm.notify(UPDATE_NOTIFICATION_ID, notification)
            prefs.lastNotifiedUpdateVersion = release.versionName
        }

        fun cancelUpdateNotification(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(UPDATE_NOTIFICATION_ID)
        }

        internal fun cleanReleaseNotes(raw: String): String {
            return raw.lines()
                .filterNot { it.trim().matches(Regex("""^\[versionCode\s*[:=]\s*\d+]$""", RegexOption.IGNORE_CASE)) }
                .joinToString("\n")
                .trim()
        }

        internal fun extractVersionCode(text: String): Long? {
            val match = Regex("""versionCode\s*[:=]\s*(\d+)""", RegexOption.IGNORE_CASE).find(text)
            return match?.groupValues?.getOrNull(1)?.toLongOrNull()
        }

        internal fun compareSemVer(remote: String, current: String): Int {
            val rParts = remote.substringBefore("-").split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
            val cParts = current.substringBefore("-").split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
            val maxLen = maxOf(rParts.size, cParts.size)
            for (i in 0 until maxLen) {
                val r = rParts.getOrElse(i) { 0 }
                val c = cParts.getOrElse(i) { 0 }
                if (r != c) return r.compareTo(c)
            }
            return 0
        }
    }
}
