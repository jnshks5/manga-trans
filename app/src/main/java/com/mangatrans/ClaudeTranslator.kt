package com.mangatrans

import android.graphics.Bitmap
import android.graphics.RectF
import android.util.Base64
import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.BadRequestException
import com.anthropic.errors.NotFoundException
import com.anthropic.errors.OverloadedException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.errors.RateLimitException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaBase64ImageSource
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaImageBlockParam
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTextBlockParam
import com.anthropic.models.beta.messages.MessageCreateParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.Duration

/**
 * Claude가 화면 이미지를 직접 보고 말풍선 위치를 찾고 한국어로 번역합니다.
 * 세로쓰기 일본어, 손글씨풍 글꼴, 문맥에 맞는 말투에 강합니다.
 */
class ClaudeTranslator(private val apiKey: String, private val model: String) : ScreenTranslator {

    private val client: AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(apiKey)
        .timeout(Duration.ofSeconds(90))
        .build()

    override suspend fun translate(
        screen: Bitmap,
        lang: SourceLang,
        history: List<Pair<String, String>>,
    ): List<Region> = withContext(Dispatchers.IO) {
        // Claude가 처리하는 크기로 미리 줄여 보내고, 받은 좌표를 원래 화면 크기로 되돌립니다.
        val (w, h) = ImageSizing.resizedSize(screen.width, screen.height)
        val sent = if (w == screen.width && h == screen.height) screen
        else Bitmap.createScaledBitmap(screen, w, h, true)
        val jpeg = ByteArrayOutputStream().use { out ->
            sent.compress(Bitmap.CompressFormat.JPEG, 85, out)
            out.toByteArray()
        }
        if (sent !== screen) sent.recycle()
        val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)

        val builder = MessageCreateParams.builder()
            .model(model)
            .maxTokens(16000L)
            .system(SYSTEM_PROMPT)
            // 번역은 깊은 추론이 덜 필요하고, 자동 번역은 빠른 응답이 중요해서 낮은 effort를 씁니다.
            .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
            .addUserMessageOfContentBlockParams(
                listOf(
                    BetaContentBlockParam.ofImage(
                        BetaImageBlockParam.builder()
                            .source(
                                BetaBase64ImageSource.builder()
                                    .mediaType(BetaBase64ImageSource.MediaType.IMAGE_JPEG)
                                    .data(b64)
                                    .build()
                            )
                            .build()
                    ),
                    BetaContentBlockParam.ofText(
                        BetaTextBlockParam.builder().text(userPrompt(w, h, lang, history)).build()
                    ),
                )
            )
        // 안전 분류기가 요청을 거절하면 서버가 다른 모델로 자동 재시도합니다(지원 모델만).
        if (model in FALLBACK_MODELS) {
            builder.addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01).fallbacksDefault()
        }

        val message = try {
            client.beta().messages().create(builder.build())
        } catch (e: UnauthorizedException) {
            throw TranslateException("API 키가 올바르지 않습니다", e)
        } catch (e: NotFoundException) {
            throw TranslateException("모델 이름을 확인해 주세요: $model", e)
        } catch (e: RateLimitException) {
            throw TranslateException("요청이 너무 많습니다. 잠시 후 다시 시도합니다", e)
        } catch (e: OverloadedException) {
            throw TranslateException("Claude 서버가 혼잡합니다. 잠시 후 다시 시도합니다", e)
        } catch (e: BadRequestException) {
            throw TranslateException("요청 오류: ${e.message}", e)
        } catch (e: AnthropicServiceException) {
            throw TranslateException("Claude API 오류 (${e.statusCode()})", e)
        } catch (e: Exception) {
            throw TranslateException("네트워크 오류: ${e.message}", e)
        }

        if (message.stopReason().orElse(null) == BetaStopReason.REFUSAL) {
            throw TranslateException("Claude가 이 화면의 번역을 거절했습니다")
        }
        val text = message.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("")
        parse(text, screen.width.toFloat() / w, screen.height.toFloat() / h, w, h)
    }

    private fun parse(text: String, sx: Float, sy: Float, w: Int, h: Int): List<Region> {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) throw TranslateException("Claude 응답을 해석하지 못했습니다")
        val arr = JSONObject(text.substring(start, end + 1)).optJSONArray("regions")
            ?: return emptyList()
        val out = ArrayList<Region>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val box = o.optJSONArray("box") ?: continue
            if (box.length() != 4) continue
            val ko = o.optString("ko").trim()
            if (ko.isEmpty()) continue
            // 이미지 밖으로 나간 좌표는 잘라낸 뒤 원래 화면 크기로 되돌립니다.
            val x1 = box.optDouble(0).toFloat().coerceIn(0f, w.toFloat())
            val y1 = box.optDouble(1).toFloat().coerceIn(0f, h.toFloat())
            val x2 = box.optDouble(2).toFloat().coerceIn(0f, w.toFloat())
            val y2 = box.optDouble(3).toFloat().coerceIn(0f, h.toFloat())
            if (x2 - x1 < 4 || y2 - y1 < 4) continue
            out += Region(RectF(x1 * sx, y1 * sy, x2 * sx, y2 * sy), o.optString("text"), ko)
        }
        return out
    }

    private fun userPrompt(w: Int, h: Int, lang: SourceLang, history: List<Pair<String, String>>): String {
        val sb = StringBuilder()
        sb.append("This screenshot is $w x $h pixels. The comic's original language is ${lang.displayName} (${lang.code}).\n")
        if (history.isNotEmpty()) {
            sb.append("\nLines translated on the previous screens (keep names, terms and each character's speech style consistent):\n")
            for ((src, ko) in history) sb.append("- ").append(src).append(" => ").append(ko).append('\n')
        }
        sb.append("\nReturn the JSON now.")
        return sb.toString()
    }

    companion object {
        private val FALLBACK_MODELS = setOf(
            "claude-opus-5-5", "claude-sonnet-5-5", "claude-opus-5", "claude-fable-5-1", "claude-fable-5-2",
        )

        private val SYSTEM_PROMPT = """
            You translate comics (manga, webtoons, comic books) into natural Korean for a reader
            who is looking at the screenshot on their phone. Your output is drawn over the original
            speech bubbles, so the reader sees your Korean in place of the original text.

            Find every piece of story text in the screenshot: speech bubbles, thought bubbles,
            narration boxes, and handwritten side remarks. Japanese text is often written vertically
            and read right to left; read it in that order. Skip everything that is not part of the
            comic: the phone status bar, the reading app's toolbars and buttons, page numbers,
            watermarks, and a small solid-colored circle that floats over the screen (it is this
            translation app's own button). Skip large stylized sound effects drawn into the art, but
            translate small sound effects or text that sits inside a bubble.

            Translate the way a professional Korean scanlation team would: natural spoken Korean that
            matches each character's personality and the relationship between speakers (반말 or
            존댓말 as fits), not a literal word-for-word rendering. Keep names consistent with the
            earlier lines you are given. Keep each translation about as long as the original so it
            fits in the bubble.

            For each region give its bounding box in absolute pixel coordinates of this image,
            [x1, y1, x2, y2] with the origin at the top left. The box should cover the area of the
            original text (the inside of the bubble), not the whole panel. Merge text that belongs to
            the same bubble into one region.

            Respond with only this JSON and nothing else:
            {"regions":[{"box":[x1,y1,x2,y2],"text":"original text","ko":"Korean translation"}]}
            If there is no story text on the screen, respond with {"regions":[]}.
        """.trimIndent()
    }
}
