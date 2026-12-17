package com.mangatrans

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * 만화 자동 역식 서비스.
 *
 * 화면을 주기적으로 캡처해 지문(작은 썸네일)을 비교합니다.
 *  - 번역을 보여주는 중 화면이 바뀌면(스크롤, 페이지 넘김) 번역을 지웁니다.
 *  - 화면이 잠시 멈추면, 번역이 지워진 깨끗한 화면을 번역 엔진에 보내고 결과를 덮어 그립니다.
 *  - 한 번 번역한 화면은 기억해 두었다가, 다시 돌아오면 바로 보여줍니다(API 비용 절약).
 */
class MangaTranslateService : AccessibilityService() {

    private enum class State { WAITING, SHOWING }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var wm: WindowManager
    private lateinit var settings: AppSettings
    private var overlay: TranslationOverlayView? = null
    private var button: FloatingButton? = null
    private var loopJob: Job? = null

    private var paused = false
    private var changeHint = false        // 스크롤 이벤트로 화면 변화를 미리 알게 된 경우
    private var retranslateRequested = false

    private val pageCache = ArrayList<Pair<ScreenSignature, List<Region>>>()
    private val history = ArrayDeque<Pair<String, String>>()

    private var claude: ClaudeTranslator? = null
    private var claudeKey: Pair<String, String>? = null
    private val local by lazy { LocalTranslator() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        settings = AppSettings(this)
        addOverlayWindows()
        loopJob = scope.launch { runLoop() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.packageName == packageName) return
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            changeHint = true
            // 스크롤이 시작되면 번역을 바로 지워 어긋난 번역이 보이지 않게 합니다.
            overlay?.clear()
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        scope.cancel()
        overlay?.let { runCatching { wm.removeView(it) } }
        button?.let { runCatching { wm.removeView(it) } }
        local.close()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- 오버레이 창

    private fun addOverlayWindows() {
        val ov = TranslationOverlayView(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        wm.addView(ov, lp)
        overlay = ov

        val btn = FloatingButton(
            this, wm,
            onTap = {
                paused = !paused
                if (paused) overlay?.clear()
                updateButton()
                toast(if (paused) "번역 일시정지" else "번역 재개")
            },
            onLongPress = {
                retranslateRequested = true
                if (paused) {
                    paused = false
                    updateButton()
                }
            },
        )
        wm.addView(btn, btn.params)
        button = btn
    }

    private var busy = false
    private var lastError = false

    private fun updateButton() {
        button?.setStatus(
            when {
                paused -> FloatingButton.Status.PAUSED
                busy -> FloatingButton.Status.BUSY
                lastError -> FloatingButton.Status.ERROR
                else -> FloatingButton.Status.IDLE
            }
        )
    }

    // ---------------------------------------------------------------- 메인 루프

    private suspend fun runLoop() {
        var state = State.WAITING
        var baseline: ScreenSignature? = null   // 번역을 띄운 직후의 화면(번역 포함)
        var prev: ScreenSignature? = null
        var stableTicks = 0

        while (scope.isActive) {
            delay(if (state == State.SHOWING) POLL_SHOWING_MS else POLL_WAITING_MS)
            if (paused) {
                state = State.WAITING; prev = null; stableTicks = 0
                continue
            }

            var skipCache = false
            if (retranslateRequested) {
                retranslateRequested = false
                overlay?.clear()
                delay(HIDE_SETTLE_MS)
                state = State.WAITING; prev = null; stableTicks = STABLE_TICKS_NEEDED
                skipCache = true
            }

            val shot = capture() ?: continue
            val sig = withContext(Dispatchers.Default) { ScreenSignature.of(shot) }

            if (state == State.SHOWING) {
                val changed = changeHint || baseline == null || baseline.diff(sig) > CHANGE_THRESHOLD
                changeHint = false
                shot.recycle()
                if (changed) {
                    overlay?.clear()
                    state = State.WAITING; prev = null; stableTicks = 0
                }
                continue
            }

            // WAITING: 번역이 지워진 상태에서 화면이 멈출 때까지 기다립니다.
            changeHint = false
            if (!skipCache) {
                stableTicks = if (prev != null && prev.diff(sig) < STABLE_THRESHOLD) stableTicks + 1 else 0
            }
            prev = sig
            if (stableTicks < STABLE_TICKS_NEEDED) {
                shot.recycle(); continue
            }

            val cached = if (skipCache) null else findCached(sig)
            val regions = cached ?: translateScreen(shot)
            shot.recycle()
            if (regions != null && cached == null) remember(sig, regions)

            // 번역하는 동안 화면이 바뀌었으면 결과를 띄우지 않고 다시 기다립니다(결과는 캐시에 남음).
            val now = capture()
            val nowSig = now?.let { withContext(Dispatchers.Default) { ScreenSignature.of(it) } }
            now?.recycle()
            if (nowSig != null && nowSig.diff(sig) > CHANGE_THRESHOLD) {
                prev = nowSig; stableTicks = 0
                continue
            }

            // 실패하거나 대사가 없어도 SHOWING으로 두어, 화면이 바뀔 때까지 같은 화면을 다시 보내지 않습니다.
            if (!regions.isNullOrEmpty()) {
                overlay?.show(regions)
                delay(BASELINE_SETTLE_MS)
                val b = capture()
                baseline = b?.let { withContext(Dispatchers.Default) { ScreenSignature.of(it) } } ?: sig
                b?.recycle()
            } else {
                baseline = sig
            }
            changeHint = false
            state = State.SHOWING
        }
    }

    private suspend fun translateScreen(shot: Bitmap): List<Region>? {
        busy = true; updateButton()
        try {
            val lang = settings.sourceLang
            val engine = engineFor() ?: return null
            val regions = engine.translate(shot, lang, history.toList())
            lastError = false
            for (r in regions) {
                if (r.source.isNotBlank()) history.addLast(r.source to r.translated)
            }
            while (history.size > HISTORY_SIZE) history.removeFirst()
            return regions
        } catch (e: TranslateException) {
            Log.w(TAG, "translate failed", e)
            lastError = true
            toast(e.message ?: "번역 실패")
            return null
        } catch (e: Exception) {
            Log.e(TAG, "translate crashed", e)
            lastError = true
            toast("번역 중 오류: ${e.message}")
            return null
        } finally {
            busy = false; updateButton()
        }
    }

    private fun engineFor(): ScreenTranslator? {
        if (settings.engine == AppSettings.Engine.LOCAL) return local
        val key = settings.apiKey
        if (key.isBlank()) {
            lastError = true
            toast("설정에서 Claude API 키를 입력해 주세요")
            return null
        }
        val id = key to settings.model
        if (claude == null || claudeKey != id) {
            claude = ClaudeTranslator(key, settings.model)
            claudeKey = id
        }
        return claude
    }

    private fun findCached(sig: ScreenSignature): List<Region>? =
        pageCache.firstOrNull { it.first.diff(sig) < CACHE_MATCH_THRESHOLD }?.second

    private fun remember(sig: ScreenSignature, regions: List<Region>) {
        pageCache.removeAll { it.first.diff(sig) < CACHE_MATCH_THRESHOLD }
        pageCache.add(0, sig to regions)
        while (pageCache.size > CACHE_SIZE) pageCache.removeAt(pageCache.lastIndex)
    }

    // ---------------------------------------------------------------- 화면 캡처

    private var warnedSecure = false

    private suspend fun capture(): Bitmap? = suspendCancellableCoroutine { cont ->
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val hb = result.hardwareBuffer
                val bmp = try {
                    Bitmap.wrapHardwareBuffer(hb, result.colorSpace)?.let { hw ->
                        hw.copy(Bitmap.Config.ARGB_8888, false).also { hw.recycle() }
                    }
                } finally {
                    hb.close()
                }
                if (cont.isActive) cont.resume(bmp) else bmp?.recycle()
            }

            override fun onFailure(errorCode: Int) {
                if (errorCode == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW && !warnedSecure) {
                    warnedSecure = true
                    toast("이 앱은 화면 캡처를 막고 있어 번역할 수 없습니다")
                }
                if (cont.isActive) cont.resume(null)
            }
        })
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val TAG = "MangaTrans"
        private const val POLL_WAITING_MS = 450L      // takeScreenshot 최소 간격은 약 333ms
        private const val POLL_SHOWING_MS = 800L
        private const val HIDE_SETTLE_MS = 120L
        private const val BASELINE_SETTLE_MS = 250L
        private const val STABLE_TICKS_NEEDED = 2     // 약 0.9초 동안 화면이 멈추면 번역
        private const val CHANGE_THRESHOLD = 6.0
        private const val STABLE_THRESHOLD = 1.5
        private const val CACHE_MATCH_THRESHOLD = 2.0
        private const val CACHE_SIZE = 40
        private const val HISTORY_SIZE = 20
    }
}
