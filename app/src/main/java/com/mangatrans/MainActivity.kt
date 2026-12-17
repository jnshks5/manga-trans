package com.mangatrans

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var settings: AppSettings
    private lateinit var updater: UpdateManager
    private lateinit var updateButton: Button
    private var pendingRelease: UpdateManager.Release? = null
    private var updating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        settings = AppSettings(this)
        updater = UpdateManager(this)

        val langGroup = findViewById<RadioGroup>(R.id.langGroup)
        val engineGroup = findViewById<RadioGroup>(R.id.engineGroup)
        val apiKey = findViewById<EditText>(R.id.apiKey)
        val model = findViewById<EditText>(R.id.model)

        langGroup.check(if (settings.sourceLang == SourceLang.EN) R.id.langEn else R.id.langJa)
        engineGroup.check(if (settings.engine == AppSettings.Engine.LOCAL) R.id.engineLocal else R.id.engineClaude)
        apiKey.setText(settings.apiKey)
        model.setText(settings.model)

        findViewById<Button>(R.id.save).setOnClickListener {
            settings.sourceLang = if (langGroup.checkedRadioButtonId == R.id.langEn) SourceLang.EN else SourceLang.JA
            settings.engine =
                if (engineGroup.checkedRadioButtonId == R.id.engineLocal) AppSettings.Engine.LOCAL else AppSettings.Engine.CLAUDE
            settings.apiKey = apiKey.text.toString()
            settings.model = model.text.toString()
            model.setText(settings.model)
            Toast.makeText(this, "저장했습니다", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.openA11y).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.downloadModels).setOnClickListener { btn ->
            btn.isEnabled = false
            scope.launch {
                val t = LocalTranslator()
                try {
                    for (lang in SourceLang.entries) t.prepare(lang, wifiOnly = true)
                    Toast.makeText(this@MainActivity, "기기 내 번역 모델을 받았습니다", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "받기 실패 (Wi-Fi 연결 확인): ${e.message}", Toast.LENGTH_LONG).show()
                } finally {
                    t.close()
                    btn.isEnabled = true
                }
            }
        }

        setupUpdate()
    }

    private fun setupUpdate() {
        findViewById<TextView>(R.id.versionInfo).text = "현재 버전 v${BuildConfig.VERSION_NAME}"
        updateButton = findViewById(R.id.checkUpdate)
        updateButton.setOnClickListener {
            val release = pendingRelease
            if (release == null) checkForUpdate(manual = true) else confirmUpdate(release)
        }
        checkForUpdate(manual = false)
    }

    private fun checkForUpdate(manual: Boolean) {
        if (updating) return
        updateButton.isEnabled = false
        updateButton.text = "업데이트 확인 중..."
        scope.launch {
            try {
                val release = updater.checkLatest()
                pendingRelease = release
                if (release != null) {
                    updateButton.text = "새 버전 v${release.version} 설치"
                    if (manual) confirmUpdate(release)
                } else {
                    updateButton.text = "업데이트 확인"
                    if (manual) toast("최신 버전입니다")
                }
            } catch (e: Exception) {
                updateButton.text = "업데이트 확인"
                if (manual) toast("업데이트 확인 실패: ${e.message}")
            } finally {
                updateButton.isEnabled = true
            }
        }
    }

    private fun confirmUpdate(release: UpdateManager.Release) {
        val sizeMb = if (release.apkSize > 0) " (%.0fMB)".format(release.apkSize / 1_048_576.0) else ""
        AlertDialog.Builder(this)
            .setTitle("v${release.version} 업데이트$sizeMb")
            .setMessage(release.notes.ifBlank { "새 버전이 있습니다." }.take(1500))
            .setPositiveButton("업데이트") { _, _ -> startUpdate(release) }
            .setNegativeButton("나중에", null)
            .show()
    }

    private fun startUpdate(release: UpdateManager.Release) {
        if (!updater.canInstall()) {
            toast("'이 출처의 앱 허용'을 켠 뒤 돌아와서 다시 눌러 주세요")
            updater.openInstallPermissionSettings()
            return
        }
        updating = true
        updateButton.isEnabled = false
        scope.launch {
            try {
                val apk = updater.download(release) { p -> updateButton.text = "내려받는 중... $p%" }
                updateButton.text = "설치 준비 중..."
                updater.install(apk)
                updateButton.text = "새 버전 v${release.version} 설치"
            } catch (e: Exception) {
                toast("업데이트 실패: ${e.message}")
                updateButton.text = "새 버전 v${release.version} 설치"
            } finally {
                updating = false
                updateButton.isEnabled = true
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    override fun onResume() {
        super.onResume()
        findViewById<TextView>(R.id.status).text =
            if (isServiceEnabled()) "● 번역 서비스 켜짐" else "○ 번역 서비스 꺼짐: 아래 버튼으로 접근성 설정에서 '만화 역식'을 켜 주세요"
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun isServiceEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, MangaTranslateService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }
}
