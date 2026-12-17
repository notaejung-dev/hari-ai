package com.example.haribot

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp

// 디지털 시계(7세그먼트 LCD) 숫자를 직접 그린다. 글꼴 파일이 필요 없다.
// 꺼진 칸도 옅게 그려서 진짜 LCD처럼 비쳐 보이게 한다.
object SevenSeg {
    // 숫자별로 켜지는 칸: a 위, b 오른쪽 위, c 오른쪽 아래, d 아래, e 왼쪽 아래, f 왼쪽 위, g 가운데
    private val ON = mapOf(
        '0' to "abcdef", '1' to "bc", '2' to "abged", '3' to "abgcd", '4' to "fgbc",
        '5' to "afgcd", '6' to "afgedc", '7' to "abc", '8' to "abcdefg", '9' to "abcdfg", ' ' to ""
    )
    // 숫자 한 칸의 폭(높이 대비)과 기울기·간격 비율
    const val DIGIT_W = 0.5f
    const val SKEW = 0.07f
    const val GAP = 0.12f
    const val COLON_W = 0.22f

    // 글자 하나가 차지하는 폭(높이 1 기준)
    fun charWidth(c: Char): Float = if (c == ':') COLON_W else DIGIT_W + SKEW + GAP

    // 글자열 전체 폭(높이 1 기준). 화면에 맞게 높이를 정할 때 쓴다
    fun textWidth(text: String): Float = text.sumOf { charWidth(it).toDouble() }.toFloat()

    // 숫자 하나를 (x, 0)에서 높이 h로 그린다
    fun DrawScope.drawDigit(c: Char, x: Float, h: Float, on: Color, off: Color) {
        val w = h * DIGIT_W
        val t = w * 0.2f          // 칸 두께
        val half = t / 2
        val sk = SKEW             // 위로 갈수록 오른쪽으로 기울인다(LCD 느낌)
        fun p(px: Float, py: Float) = Offset(x + px + (h - py) * sk, py)
        // 가로 칸: 왼쪽 끝 x1~오른쪽 끝 x2, 가운데 높이 y
        fun hSeg(y: Float): Path = Path().apply {
            val x1 = half + 1f; val x2 = w - half - 1f
            moveTo(p(x1, y).x, p(x1, y).y)
            lineTo(p(x1 + half, y - half).x, p(x1 + half, y - half).y)
            lineTo(p(x2 - half, y - half).x, p(x2 - half, y - half).y)
            lineTo(p(x2, y).x, p(x2, y).y)
            lineTo(p(x2 - half, y + half).x, p(x2 - half, y + half).y)
            lineTo(p(x1 + half, y + half).x, p(x1 + half, y + half).y)
            close()
        }
        // 세로 칸: 가운데 x, 위 y1~아래 y2
        fun vSeg(cx: Float, y1: Float, y2: Float): Path = Path().apply {
            val a = y1 + 1f; val b = y2 - 1f
            moveTo(p(cx, a).x, p(cx, a).y)
            lineTo(p(cx + half, a + half).x, p(cx + half, a + half).y)
            lineTo(p(cx + half, b - half).x, p(cx + half, b - half).y)
            lineTo(p(cx, b).x, p(cx, b).y)
            lineTo(p(cx - half, b - half).x, p(cx - half, b - half).y)
            lineTo(p(cx - half, a + half).x, p(cx - half, a + half).y)
            close()
        }
        val top = half; val mid = h / 2; val bottom = h - half
        val left = half; val right = w - half
        val segs = mapOf(
            'a' to hSeg(top), 'g' to hSeg(mid), 'd' to hSeg(bottom),
            'f' to vSeg(left, top, mid), 'b' to vSeg(right, top, mid),
            'e' to vSeg(left, mid, bottom), 'c' to vSeg(right, mid, bottom)
        )
        val lit = ON[c] ?: ""
        segs.forEach { (name, path) -> drawPath(path, if (name in lit) on else off) }
    }

    // 쌍점(:)을 그린다. blink가 false면 옅게
    fun DrawScope.drawColon(x: Float, h: Float, on: Color) {
        val s = h * 0.09f
        val cx = x + COLON_W * h / 2 - s / 2
        listOf(h * 0.32f, h * 0.68f).forEach { cy ->
            val dx = (h - cy) * SKEW
            drawRect(on, Offset(cx + dx, cy - s / 2), androidx.compose.ui.geometry.Size(s, s))
        }
    }
}

// 7세그먼트 글자열(숫자, 빈칸, 쌍점)을 높이 height로 그리는 화면 요소
@Composable
fun SevenSegText(text: String, height: Dp, on: Color, off: Color, modifier: Modifier = Modifier) {
    val width = height * SevenSeg.textWidth(text)
    Canvas(modifier.size(width, height)) {
        val h = size.height
        var x = 0f
        with(SevenSeg) {
            text.forEach { c ->
                if (c == ':') drawColon(x, h, on) else drawDigit(c, x, h, on, off)
                x += charWidth(c) * h
            }
        }
    }
}
