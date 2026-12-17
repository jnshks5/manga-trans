package com.mangatrans

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.round

/**
 * Claude가 이미지를 처리하는 크기를 계산합니다.
 * 이 크기로 미리 줄여 보내면, Claude가 돌려준 픽셀 좌표를 그대로 쓸 수 있습니다.
 * (Claude 4.7 이후 모델: 긴 변 최대 2576px, 시각 토큰 최대 4784)
 */
object ImageSizing {
    const val MAX_EDGE = 2576
    const val MAX_TOKENS = 4784

    fun resizedSize(width: Int, height: Int, maxEdge: Int = MAX_EDGE, maxTokens: Int = MAX_TOKENS): Pair<Int, Int> {
        fun fits(w: Int, h: Int): Boolean {
            val cw = ceil(w / 28.0).toInt()
            val ch = ceil(h / 28.0).toInt()
            return cw * 28 <= maxEdge && ch * 28 <= maxEdge && cw * ch <= maxTokens
        }
        if (fits(width, height)) return width to height
        if (height > width) {
            val (h, w) = resizedSize(height, width, maxEdge, maxTokens)
            return w to h
        }
        val aspect = width.toDouble() / height
        var lo = 1
        var hi = width
        while (lo + 1 < hi) {
            val mid = (lo + hi) / 2
            // Python round() 와 같은 반올림(짝수 쪽) = kotlin.math.round
            if (fits(mid, max(round(mid / aspect).toInt(), 1))) lo = mid else hi = mid
        }
        return lo to max(round(lo / aspect).toInt(), 1)
    }
}
