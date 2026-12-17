package com.mangatrans

import android.graphics.Bitmap
import android.graphics.RectF

/** 화면 좌표(px) 기준의 번역 영역 하나. */
data class Region(val box: RectF, val source: String, val translated: String)

/** 화면 한 장을 받아 말풍선별 번역을 돌려주는 엔진. */
interface ScreenTranslator {
    /**
     * @param history 최근에 번역한 (원문, 번역) 쌍. 용어와 말투를 맞추는 데 씁니다.
     */
    suspend fun translate(screen: Bitmap, lang: SourceLang, history: List<Pair<String, String>>): List<Region>

    fun close() {}
}

class TranslateException(message: String, cause: Throwable? = null) : Exception(message, cause)
