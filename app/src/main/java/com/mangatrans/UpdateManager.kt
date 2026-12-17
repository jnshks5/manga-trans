package com.mangatrans

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * GitHub Releases 에서 새 버전을 찾아 Android 다운로드 관리자로 내려받습니다.
 *
 * 이 앱은 직접 설치하지 않습니다(앱 설치 권한 없음). 사용자가 다운로드 완료 알림을 탭하면
 * Android 가 설치 화면을 엽니다. 업데이트가 끝나면 [UpdateCleanupReceiver] 가 받은 APK 를 지웁니다.
 */
class UpdateManager(private val context: Context) {

    data class Release(val version: String, val apkUrl: String, val apkSize: Long, val notes: String)

    sealed class DownloadState {
        data object None : DownloadState()
        data class Running(val percent: Int) : DownloadState()
        data object Done : DownloadState()
        data object Failed : DownloadState()
    }

    private val dm = context.getSystemService(DownloadManager::class.java)
    private val prefs = context.getSharedPreferences("update", Context.MODE_PRIVATE)

    /** 지금 버전보다 새 Release 가 있으면 돌려주고, 없으면 null. */
    suspend fun checkLatest(): Release? = withContext(Dispatchers.IO) {
        val conn = URL("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest")
            .openConnection() as HttpURLConnection
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        try {
            when (conn.responseCode) {
                200 -> {}
                404 -> return@withContext null // 아직 Release 가 없음
                else -> throw IllegalStateException("GitHub 응답 ${conn.responseCode}")
            }
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val version = json.getString("tag_name").removePrefix("v")
            if (compareVersions(version, BuildConfig.VERSION_NAME) <= 0) return@withContext null
            val assets = json.getJSONArray("assets")
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.getString("name").endsWith(".apk")) {
                    return@withContext Release(
                        version, a.getString("browser_download_url"), a.optLong("size"), json.optString("body"),
                    )
                }
            }
            null
        } finally {
            conn.disconnect()
        }
    }

    /** 다운로드 관리자에 APK 다운로드를 맡깁니다. 완료 알림을 탭하면 설치 화면이 열립니다. */
    fun startDownload(release: Release) {
        removeDownloaded() // 이전에 받아 둔 APK 정리
        val request = DownloadManager.Request(Uri.parse(release.apkUrl))
            .setTitle("만화 역식 v${release.version}")
            .setDescription("다운로드가 끝나면 이 알림을 눌러 설치하세요")
            .setMimeType(APK_MIME)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "MangaTrans-v${release.version}.apk")
        val id = dm.enqueue(request)
        prefs.edit().putLong(KEY_ID, id).putString(KEY_VERSION, release.version).apply()
    }

    /** 내려받는 중인(또는 받아 둔) 버전. */
    val downloadingVersion: String? get() = prefs.getString(KEY_VERSION, null)

    fun downloadState(): DownloadState {
        val id = prefs.getLong(KEY_ID, -1)
        if (id < 0) return DownloadState.None
        dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
            if (!c.moveToFirst()) return DownloadState.None
            return when (c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                DownloadManager.STATUS_SUCCESSFUL -> DownloadState.Done
                DownloadManager.STATUS_FAILED -> DownloadState.Failed
                else -> {
                    val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    DownloadState.Running(if (total > 0) (done * 100 / total).toInt() else 0)
                }
            }
        }
        return DownloadState.None
    }

    /** Android 다운로드 목록을 엽니다. 받은 APK 를 눌러 설치할 수 있습니다. */
    fun openDownloads() {
        context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** 받아 둔 APK 를 지웁니다(다운로드 관리자 기록과 파일 모두). */
    fun removeDownloaded() {
        val id = prefs.getLong(KEY_ID, -1)
        if (id >= 0) runCatching { dm.remove(id) }
        prefs.edit().remove(KEY_ID).remove(KEY_VERSION).apply()
    }

    /** 이미 설치를 마친 버전의 APK 가 남아 있으면 지웁니다. */
    fun cleanupIfInstalled() {
        val v = downloadingVersion ?: return
        if (compareVersions(v, BuildConfig.VERSION_NAME) <= 0) removeDownloaded()
    }

    companion object {
        private const val APK_MIME = "application/vnd.android.package-archive"
        private const val KEY_ID = "downloadId"
        private const val KEY_VERSION = "downloadVersion"

        /** "1.2.10" 과 "1.2.9" 처럼 숫자 단위로 비교합니다. */
        fun compareVersions(a: String, b: String): Int {
            val pa = a.split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            val pb = b.split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(pa.size, pb.size)) {
                val c = (pa.getOrElse(i) { 0 }).compareTo(pb.getOrElse(i) { 0 })
                if (c != 0) return c
            }
            return 0
        }
    }
}

/** 앱이 새 버전으로 바뀌면(앱을 열지 않아도) Android 가 호출합니다. 받아 둔 APK 를 지웁니다. */
class UpdateCleanupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            UpdateManager(context).cleanupIfInstalled()
        }
    }
}
