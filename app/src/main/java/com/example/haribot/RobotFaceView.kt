package com.example.haribot

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

// 하리의 상태(표정). HAPPY·SURPRISED·SAD는 짧은 리액션용
enum class RobotState {
    IDLE, LISTENING, THINKING, SPEAKING, SLEEPING, DIZZY, HAPPY, SURPRISED, SAD
}

// 화면 배경색: 눈이 또렷하게 보이도록 거의 검정(눈 모양을 깎는 데에도 같은 색을 쓴다)
private val BG = Color(0xFF040607)
// 하리의 눈·입 색: 민트색 한 가지로 통일한다
private val MINT = Color(0xFF3BE3C4)
// 잘 때는 같은 민트를 어둡게
private val MINT_DIM = Color(0xFF1C7566)

// 상태별 눈 모양 목표값(값이 부드럽게 바뀌면서 눈 모양이 변형된다)
private data class EyeShape(
    val open: Float,    // 눈 높이 배율
    val width: Float,   // 눈 너비 배율
    val topCut: Float,  // 0~0.6: 눈 위쪽을 깎는 정도(걱정·시무룩·생각)
    val tilt: Float,    // 깎는 선의 기울기(도). 양수면 바깥쪽이 내려가 처진 눈, 음수면 안쪽이 내려감
    val smile: Float,   // 0~1: 아래를 둥글게 파서 초승달 웃는 눈
    val lookX: Float,   // 상태가 주는 시선 쏠림(가로)
    val lookY: Float,   // 상태가 주는 시선 쏠림(세로)
    val squint: Float   // 오른쪽 눈만 작게(생각할 때)
)

private fun shapeOf(state: RobotState) = when (state) {
    RobotState.IDLE -> EyeShape(1f, 1f, 0f, 0f, 0f, 0f, 0f, 0f)
    RobotState.LISTENING -> EyeShape(1.08f, 1.04f, 0f, 0f, 0f, 0f, -0.1f, 0f)
    RobotState.THINKING -> EyeShape(0.9f, 1f, 0.22f, -10f, 0f, 0.6f, -0.7f, 0.2f)
    RobotState.SPEAKING -> EyeShape(1f, 1.02f, 0f, 0f, 0.12f, 0f, 0f, 0f)
    RobotState.SLEEPING -> EyeShape(1f, 1f, 0f, 0f, 0f, 0f, 0.3f, 0f)
    RobotState.DIZZY -> EyeShape(1f, 1f, 0f, 0f, 0f, 0f, 0f, 0f)
    RobotState.HAPPY -> EyeShape(1f, 1.06f, 0f, 0f, 0.72f, 0f, -0.15f, 0f)
    RobotState.SURPRISED -> EyeShape(1.18f, 1.08f, 0f, 0f, 0f, 0f, -0.15f, 0f)
    RobotState.SAD -> EyeShape(0.9f, 1.06f, 0.3f, 16f, 0f, 0f, 0.45f, 0f)
}

@Composable
fun RobotFaceScreen(
    state: RobotState,
    eyeTargetX: Float,
    eyeTargetY: Float,
    // 태블릿 기울기에 맞춰 얼굴 전체를 기울이는 각도
    tiltDegrees: Float = 0f,
    // 말할 때 소리 크기(0~1). -1이면 크기를 몰라 일정하게 입을 움직인다
    mouthLevel: Float = 0f,
    onFaceTap: () -> Unit
) {
    val shape = shapeOf(state)
    val currentState by rememberUpdatedState(state)

    // 눈 모양이 말랑하게 변형되도록 스프링 애니메이션으로 값을 바꾼다
    val morph = spring<Float>(dampingRatio = 0.62f, stiffness = 220f)
    val open by animateFloatAsState(shape.open, morph, label = "open")
    val widthMul by animateFloatAsState(shape.width, morph, label = "width")
    val topCut by animateFloatAsState(shape.topCut, morph, label = "topCut")
    val tilt by animateFloatAsState(shape.tilt, morph, label = "tilt")
    val smile by animateFloatAsState(shape.smile, morph, label = "smile")
    val squint by animateFloatAsState(shape.squint, morph, label = "squint")
    val color by animateColorAsState(
        if (state == RobotState.SLEEPING) MINT_DIM else MINT, tween(500), label = "color"
    )

    // 표정이 바뀌는 순간 눈이 살짝 찌그러졌다가 통 튀어 돌아온다
    val squash = remember { Animatable(1f) }
    LaunchedEffect(state) {
        squash.snapTo(0.82f)
        squash.animateTo(1f, spring(dampingRatio = 0.38f, stiffness = 420f))
    }

    // 가만히 있을 때 가끔 두리번거리는 시선
    val glanceX = remember { Animatable(0f) }
    val glanceY = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(Random.nextLong(1500, 4500))
            if (currentState == RobotState.IDLE || currentState == RobotState.LISTENING) {
                val tx = Random.nextFloat() * 0.6f - 0.3f
                val ty = Random.nextFloat() * 0.3f - 0.15f
                launch { glanceX.animateTo(tx, tween(140)) }
                glanceY.animateTo(ty, tween(140))
                delay(Random.nextLong(400, 1200))
                launch { glanceX.animateTo(0f, tween(240)) }
                glanceY.animateTo(0f, tween(240))
            }
        }
    }
    // 얼굴 추적 위치 + 상태 쏠림 + 두리번을 합쳐 부드럽게 따라간다
    val gazeSpring = spring<Float>(dampingRatio = 0.8f, stiffness = 140f)
    val gazeX by animateFloatAsState(
        (eyeTargetX + shape.lookX + glanceX.value).coerceIn(-1.2f, 1.2f), gazeSpring, label = "gazeX"
    )
    val gazeY by animateFloatAsState(
        (eyeTargetY + shape.lookY + glanceY.value).coerceIn(-1.2f, 1.2f), gazeSpring, label = "gazeY"
    )

    // 깜빡임: 2~5.5초마다 무작위, 가끔 두 번 연달아
    val blink = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(Random.nextLong(2200, 5500))
            if (currentState == RobotState.SLEEPING || currentState == RobotState.DIZZY) continue
            val times = if (Random.nextFloat() < 0.2f) 2 else 1
            repeat(times) {
                runCatching {
                    blink.animateTo(1f, tween(70))
                    blink.animateTo(0f, tween(120))
                }
                delay(90)
            }
        }
    }

    // 계속 도는 애니메이션들: 숨쉬기, 생각 점, 어지러운 소용돌이, 잠꼬대 Z
    val inf = rememberInfiniteTransition(label = "face")
    val breath by inf.animateFloat(
        0f, 1f, infiniteRepeatable(tween(3200, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breath"
    )
    val phase by inf.animateFloat(
        0f, 1f, infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "phase"
    )
    val spin by inf.animateFloat(
        0f, 360f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "spin"
    )
    val zPhase by inf.animateFloat(
        0f, 1f, infiniteRepeatable(tween(2600, easing = LinearEasing)), label = "z"
    )
    val fallbackMouth by inf.animateFloat(
        0.15f, 0.8f, infiniteRepeatable(tween(170), RepeatMode.Reverse), label = "fallbackMouth"
    )
    // 입 벌림: 소리 크기를 알면 그대로, 모르면 일정한 움직임
    val mouthTarget = when {
        state != RobotState.SPEAKING -> 0f
        mouthLevel < 0f -> fallbackMouth
        else -> mouthLevel
    }
    val mouthOpen by animateFloatAsState(mouthTarget, tween(60), label = "mouth")

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .background(BG)
            .clickable { onFaceTap() }
    ) {
        // 어지러울 때는 얼굴이 좌우로 비틀거린다
        val wobble = if (state == RobotState.DIZZY) sin(Math.toRadians(spin * 2.0)).toFloat() * 6f else 0f
        rotate(degrees = tiltDegrees + wobble, pivot = center) {
            val w = size.width
            val h = size.height
            // 큰 동그란 눈: 화면 크기에 맞춰 지름을 정한다
            val d = min(w * 0.2f, h * 0.42f)
            val sq = squash.value
            val ew = d * 1.05f * widthMul * (1f + (1f - sq) * 0.45f)
            val ehBase = d * 0.95f * (1f + breath * 0.02f)
            val spacing = w * 0.2f
            val gx = gazeX * (w * 0.045f)
            val gy = gazeY * (h * 0.05f)
            val eyeY = h * 0.43f + gy - breath * h * 0.005f
            val blinkMul = 1f - blink.value * 0.93f
            val stroke = h * 0.022f

            when (state) {
                RobotState.DIZZY -> {
                    // 빙글빙글 소용돌이 눈
                    listOf(-1, 1).forEach { side ->
                        drawSpiral(Offset(w / 2f + side * spacing + gx, eyeY), ew * 0.45f, spin * side, color, stroke)
                    }
                }
                RobotState.SLEEPING -> {
                    // 감은 눈: 아래로 둥근 굵은 곡선
                    listOf(-1, 1).forEach { side ->
                        val cx = w / 2f + side * spacing + gx
                        drawArc(
                            color = color, startAngle = 20f, sweepAngle = 140f, useCenter = false,
                            topLeft = Offset(cx - ew * 0.4f, eyeY - h * 0.06f),
                            size = Size(ew * 0.8f, h * 0.1f),
                            style = Stroke(width = stroke * 1.3f, cap = StrokeCap.Round)
                        )
                    }
                }
                else -> {
                    listOf(-1, 1).forEach { side ->
                        val cx = w / 2f + side * spacing + gx
                        val squintMul = if (side == 1) 1f - squint else 1f
                        val eh = max(ehBase * open * blinkMul * squintMul * sq, h * 0.02f)
                        drawFlatEye(cx, eyeY, ew, eh, color, topCut, tilt, smile, side)
                    }
                }
            }

            drawMouth(state, Offset(w / 2f + gx * 0.3f, h * 0.77f + gy * 0.2f), w, h, color, mouthOpen, phase, stroke)

            // 생각 중: 오른쪽 위에 점 세 개가 차례로 커졌다 작아진다
            if (state == RobotState.THINKING) {
                for (i in 0..2) {
                    val pulse = ((sin((phase - i * 0.2f) * 2f * PI) + 1.0) / 2.0).toFloat()
                    drawCircle(
                        color = color.copy(alpha = 0.4f + 0.6f * pulse),
                        radius = h * 0.014f * (0.7f + 0.6f * pulse),
                        center = Offset(w / 2f + spacing + ew * 0.75f + i * w * 0.03f, eyeY - ehBase * 0.6f - i * h * 0.03f)
                    )
                }
            }

            // 자는 중: Z 세 개가 위로 떠오르며 사라진다
            if (state == RobotState.SLEEPING) {
                for (i in 0..2) {
                    val p = (zPhase + i / 3f) % 1f
                    val s = h * (0.025f + 0.03f * p)
                    val x = w / 2f + spacing + ew * 0.5f + p * w * 0.05f
                    val y = eyeY - h * 0.06f - p * h * 0.22f
                    val z = Path().apply {
                        moveTo(x, y); lineTo(x + s, y); lineTo(x, y + s); lineTo(x + s, y + s)
                    }
                    drawPath(
                        z, color.copy(alpha = sin(p * PI).toFloat()),
                        style = Stroke(width = stroke * 0.5f, cap = StrokeCap.Round)
                    )
                }
            }
        }
    }
}

// 눈 하나: 테두리 없는 민트색 타원을 그리고, 위를 비스듬히 깎거나 아래를 파서 표정을 만든다
private fun DrawScope.drawFlatEye(
    cx: Float, cy: Float, ew: Float, eh: Float, color: Color,
    topCut: Float, tilt: Float, smile: Float, side: Int
) {
    val left = cx - ew / 2f
    val top = cy - eh / 2f
    val pad = ew * 0.05f
    // 깎는 도형이 옆 눈을 건드리지 않게 이 눈 자리 안에서만 그린다
    clipRect(left - pad, top - pad, left + ew + pad, top + eh + pad) {
        drawOval(color, topLeft = Offset(left, top), size = Size(ew, eh))
        // 위쪽 깎기: 걱정·시무룩하면 바깥쪽이 처지고, 생각할 땐 안쪽이 내려간다
        if (topCut > 0.01f) {
            val py = top + topCut * eh
            rotate(degrees = side * tilt, pivot = Offset(cx, py)) {
                drawRect(BG, topLeft = Offset(cx - ew * 1.5f, py - eh * 2f), size = Size(ew * 3f, eh * 2f))
            }
        }
        // 아래쪽 파기: 많이 팔수록 초승달 모양 웃는 눈이 된다
        if (smile > 0.01f) {
            drawOval(
                BG,
                topLeft = Offset(cx - ew * 0.78f, top + eh - eh * smile * 0.82f),
                size = Size(ew * 1.56f, eh * 1.3f)
            )
        }
    }
}

// 소용돌이 눈(어지러울 때)
private fun DrawScope.drawSpiral(c: Offset, maxR: Float, rotationDeg: Float, color: Color, stroke: Float) {
    val path = Path()
    val steps = 90
    val turns = 3
    val base = Math.toRadians(rotationDeg.toDouble())
    for (i in 0..steps) {
        val t = i / steps.toFloat()
        val ang = t * turns * 2 * PI + base
        val rr = maxR * t
        val x = c.x + (cos(ang) * rr).toFloat()
        val y = c.y + (sin(ang) * rr).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(path, color, style = Stroke(width = stroke, cap = StrokeCap.Round))
}

// 상태별 입 모양
private fun DrawScope.drawMouth(
    state: RobotState, m: Offset, w: Float, h: Float, color: Color,
    mouthOpen: Float, phase: Float, stroke: Float
) {
    val round = Stroke(width = stroke, cap = StrokeCap.Round)
    when (state) {
        RobotState.SPEAKING -> {
            // 소리 크기에 맞춰 벌어지는 입
            val mw = w * (0.055f + 0.02f * mouthOpen)
            val mh = h * (0.016f + 0.085f * mouthOpen)
            drawRoundRect(
                color = color, topLeft = Offset(m.x - mw / 2f, m.y - mh / 2f), size = Size(mw, mh),
                cornerRadius = CornerRadius(min(mw, mh) / 2f, min(mw, mh) / 2f)
            )
        }
        RobotState.HAPPY -> {
            // 활짝 웃는 입(반달)
            drawArc(color, 0f, 180f, true, topLeft = Offset(m.x - w * 0.055f, m.y - h * 0.055f), size = Size(w * 0.11f, h * 0.11f))
        }
        RobotState.SURPRISED -> {
            // 놀라서 동그랗게 벌린 입
            drawOval(color, topLeft = Offset(m.x - w * 0.02f, m.y - h * 0.04f), size = Size(w * 0.04f, h * 0.08f))
        }
        RobotState.LISTENING -> {
            // 귀 기울이는 작은 "오" 입
            drawOval(color, topLeft = Offset(m.x - w * 0.014f, m.y - h * 0.022f), size = Size(w * 0.028f, h * 0.044f), style = round)
        }
        RobotState.THINKING -> {
            // 한쪽으로 비뚤어진 입
            drawLine(color, Offset(m.x - w * 0.005f, m.y + h * 0.006f), Offset(m.x + w * 0.04f, m.y - h * 0.012f), stroke, StrokeCap.Round)
        }
        RobotState.SAD -> {
            // 시무룩한 입(뒤집힌 곡선)
            drawArc(color, 200f, 140f, false, topLeft = Offset(m.x - w * 0.045f, m.y), size = Size(w * 0.09f, h * 0.07f), style = round)
        }
        RobotState.SLEEPING -> {
            drawLine(color, Offset(m.x - w * 0.015f, m.y), Offset(m.x + w * 0.015f, m.y), stroke * 0.7f, StrokeCap.Round)
        }
        RobotState.DIZZY -> {
            // 구불구불한 입
            val path = Path()
            val mw = w * 0.1f
            for (i in 0..40) {
                val t = i / 40f
                val x = m.x - mw / 2f + mw * t
                val y = m.y + sin((t * 4f + phase) * 2f * PI).toFloat() * h * 0.012f
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color, style = round)
        }
        RobotState.IDLE -> {
            // 잔잔한 미소
            drawArc(color, 20f, 140f, false, topLeft = Offset(m.x - w * 0.045f, m.y - h * 0.05f), size = Size(w * 0.09f, h * 0.07f), style = round)
        }
    }
}
