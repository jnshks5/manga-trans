package com.mangatrans

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs

/**
 * 화면을 아주 작은 흑백 썸네일로 줄인 "지문".
 * 두 지문의 평균 밝기 차이(0~255)로 화면이 바뀌었는지 판단합니다.
 */
class ScreenSignature private constructor(private val luma: IntArray) {

    fun diff(other: ScreenSignature): Double {
        if (other.luma.size != luma.size) return 255.0
        var sum = 0L
        for (i in luma.indices) sum += abs(luma[i] - other.luma[i])
        return sum.toDouble() / luma.size
    }

    companion object {
        private const val W = 27
        private const val H = 48

        fun of(bitmap: Bitmap): ScreenSignature {
            val small = Bitmap.createScaledBitmap(bitmap, W, H, true)
            val px = IntArray(W * H)
            small.getPixels(px, 0, W, 0, 0, W, H)
            if (small !== bitmap) small.recycle()
            val luma = IntArray(px.size) { i ->
                val c = px[i]
                (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
            }
            return ScreenSignature(luma)
        }
    }
}
