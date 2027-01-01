/*
 * Copyright (C) 2026 f19t
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.ext.lockscreen

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.util.PathParser

/** 一行时间的线条，坐标以数字高 [UNIT] 份为单位，起点在左上角。 */
internal class StrokeText(val digits: Path, val dots: List<Pair<Float, Float>>, val width: Float)

/** 自己画的数字，只有中线。路径与主仓库 docs/效果图/锁屏.html 相同。 */
internal object StrokeDigits {
    const val UNIT = 100f
    /** 四周给线宽留的空，效果图里的时钟高度包含它。 */
    const val MARGIN = 8f
    const val BOX = UNIT + 2 * MARGIN

    private const val SPACING = 22f
    private const val COLON_WIDTH = 2f
    private const val BOWL = "M0 69C0 50 8 39 23.5 39S46 50 46 69.5 38 100 23 100 0 88 0 69"
    private const val SIX = "M42 15C38 5 32 0 24 0 8 0 0 18 0 50V69$BOWL"

    private class Glyph(val width: Float, data: String, turned: Boolean = false) {
        val path: Path =
            PathParser.createPathFromPathData(data).apply {
                if (turned) {
                    transform(Matrix().apply { setRotate(180f, width / 2, 50f) })
                }
            }
    }

    private val glyphs: List<Glyph> by lazy {
        listOf(
            Glyph(46f, "M23 0C38 0 46 11 46 32V68C46 89 38 100 23 100S0 89 0 68V32C0 11 8 0 23 0Z"),
            Glyph(19f, "M0 15L19 0V100"),
            Glyph(46f, "M1 27C1 10 9 0 23 0S45 9 45 25C45 33 42 39 37 46.5L1 100H46"),
            Glyph(
                46f,
                "M2 20C5 7 12 0 23 0 37 0 44 9 44 24S36 47 19 47" +
                    "C37 47 46 57 46 73S37 100 23 100C10 100 2 92 0 78",
            ),
            Glyph(49f, "M36 100V0L0 69H49"),
            Glyph(
                46f,
                "M41 0H8L4 46C9 40 16 37 24 37 38 37 46 48 46 68S37 100 22 100C10 100 3 93 0 81",
            ),
            Glyph(46f, SIX),
            Glyph(45f, "M0 0H45L15 100"),
            Glyph(
                46f,
                "M23 46C10 46 3 37 3 23S10 0 23 0 43 9 43 23 36 46 23 46Z" +
                    "M23 46C8 46 0 56 0 73S8 100 23 100 46 90 46 73 38 46 23 46Z",
            ),
            Glyph(46f, SIX, turned = true),
        )
    }

    /** [text] 只能包含 0 到 9 和冒号。 */
    fun layout(text: String): StrokeText {
        val digits = Path()
        val dots = mutableListOf<Pair<Float, Float>>()
        var x = 0f
        var last = ' '
        for (char in text) {
            // 4 的左上角是空的，往前收；1 的右边是直线，往后让
            if (last != ' ' && char == '4') x -= 6f
            if (last == '1') x += 3f
            last = char
            if (char == ':') {
                dots += (x + 1f) to 33f
                dots += (x + 1f) to 67f
                x += COLON_WIDTH + SPACING
            } else {
                val glyph = glyphs[char - '0']
                digits.addPath(glyph.path, x, 0f)
                x += glyph.width + SPACING
            }
        }
        // 按看得见的笔画居中：个别数字的笔画没有占满自己的宽度
        val ink = RectF()
        digits.computeBounds(ink, true)
        digits.offset(-ink.left, 0f)
        return StrokeText(digits, dots.map { (dx, dy) -> dx - ink.left to dy }, ink.width())
    }
}
