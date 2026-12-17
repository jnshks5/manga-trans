package com.mangatrans

import android.graphics.Bitmap
import android.graphics.RectF
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.tasks.await

/**
 * Google ML Kit으로 기기 안에서 글자를 인식하고 번역합니다.
 * 무료이고 인터넷 없이 동작하지만(모델을 처음 한 번 받은 뒤), 세로쓰기와 문맥 번역에 약합니다.
 */
class LocalTranslator : ScreenTranslator {
    private val recognizers = HashMap<SourceLang, TextRecognizer>()
    private val translators = HashMap<SourceLang, Translator>()

    private fun recognizer(lang: SourceLang) = recognizers.getOrPut(lang) {
        when (lang) {
            SourceLang.JA -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
            SourceLang.EN -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }
    }

    private fun translator(lang: SourceLang) = translators.getOrPut(lang) {
        val src = when (lang) {
            SourceLang.JA -> TranslateLanguage.JAPANESE
            SourceLang.EN -> TranslateLanguage.ENGLISH
        }
        Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(TranslateLanguage.KOREAN).build()
        )
    }

    /** 번역 모델을 미리 받습니다(언어당 약 30MB). */
    suspend fun prepare(lang: SourceLang, wifiOnly: Boolean) {
        val cond = DownloadConditions.Builder().apply { if (wifiOnly) requireWifi() }.build()
        translator(lang).downloadModelIfNeeded(cond).await()
    }

    override suspend fun translate(
        screen: Bitmap,
        lang: SourceLang,
        history: List<Pair<String, String>>,
    ): List<Region> {
        try {
            prepare(lang, wifiOnly = false)
        } catch (e: Exception) {
            throw TranslateException("기기 내 번역 모델을 받지 못했습니다", e)
        }
        val result = recognizer(lang).process(InputImage.fromBitmap(screen, 0)).await()
        val out = ArrayList<Region>()
        for (block in result.textBlocks) {
            val box = block.boundingBox ?: continue
            val joiner = if (lang == SourceLang.JA) "" else " "
            val source = block.lines.joinToString(joiner) { it.text }.trim()
            // 글자가 거의 없거나 기호뿐인 블록(잡음)은 건너뜁니다.
            if (source.count { it.isLetter() } < 2) continue
            val ko = translator(lang).translate(source).await().trim()
            if (ko.isEmpty()) continue
            out += Region(RectF(box), source, ko)
        }
        return out
    }

    override fun close() {
        recognizers.values.forEach { it.close() }
        translators.values.forEach { it.close() }
        recognizers.clear()
        translators.clear()
    }
}
