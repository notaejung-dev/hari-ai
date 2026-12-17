package com.example.haribot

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate

enum class RobotState {
    IDLE, LISTENING, THINKING, SPEAKING, SLEEPING, DIZZY
}

@Composable
fun RobotFaceScreen(
    state: RobotState,
    eyeTargetX: Float,
    eyeTargetY: Float,
    // 태블릿 기울기에 맞춰 얼굴 전체를 기울이는 각도
    tiltDegrees: Float = 0f,
    onFaceTap: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "face")
    val blinkScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = keyframes {
                durationMillis = 4000
                1f at 0
                1f at 3700
                0.08f at 3850
                1f at 4000
            }
        ), label = "blink"
    )

    val mouthOpen by infiniteTransition.animateFloat(
        initialValue = 10f,
        targetValue = 55f,
        animationSpec = infiniteRepeatable(
            animation = tween(180, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ), label = "mouth"
    )

    val eyeColor = when (state) {
        RobotState.IDLE -> Color(0xFF4FC3F7)
        RobotState.LISTENING -> Color(0xFF69F0AE)
        RobotState.THINKING -> Color(0xFFB388FF)
        RobotState.SPEAKING -> Color(0xFF40C4FF)
        RobotState.SLEEPING -> Color(0xFF546E7A)
        RobotState.DIZZY -> Color(0xFFFFD54F)
    }

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0E14))
            .clickable { onFaceTap() }
    ) {
      rotate(degrees = tiltDegrees, pivot = center) {
        val w = size.width
        val h = size.height
        val eyeWidth = w * 0.16f
        val eyeHeightBase = h * 0.34f
        val eyeSpacing = w * 0.22f

        val gazeX = eyeTargetX * (w * 0.045f)
        val gazeY = eyeTargetY * (h * 0.04f)

        val currentEyeHeight = when (state) {
            RobotState.SLEEPING -> 16f
            RobotState.LISTENING -> eyeHeightBase * 1.12f
            else -> eyeHeightBase * blinkScale
        }

        if (state == RobotState.DIZZY) {
            // 어지러운 표정: 두 눈을 X 모양으로 그린다
            val r = eyeWidth * 0.42f
            listOf(-eyeSpacing, eyeSpacing).forEach { dx ->
                val cx = (w / 2f) + dx + gazeX
                val cy = h * 0.42f + gazeY
                drawLine(eyeColor, Offset(cx - r, cy - r), Offset(cx + r, cy + r), strokeWidth = 22f)
                drawLine(eyeColor, Offset(cx - r, cy + r), Offset(cx + r, cy - r), strokeWidth = 22f)
            }
        } else {
            drawRoundRect(
                color = eyeColor,
                topLeft = Offset((w / 2f) - eyeSpacing - (eyeWidth / 2f) + gazeX, (h * 0.42f) - (currentEyeHeight / 2f) + gazeY),
                size = Size(eyeWidth, currentEyeHeight),
                cornerRadius = CornerRadius(eyeWidth * 0.45f, eyeWidth * 0.45f)
            )
            drawRoundRect(
                color = eyeColor,
                topLeft = Offset((w / 2f) + eyeSpacing - (eyeWidth / 2f) + gazeX, (h * 0.42f) - (currentEyeHeight / 2f) + gazeY),
                size = Size(eyeWidth, currentEyeHeight),
                cornerRadius = CornerRadius(eyeWidth * 0.45f, eyeWidth * 0.45f)
            )
        }

        val mouthCenterX = (w / 2f) + (gazeX * 0.3f)
        val mouthCenterY = h * 0.72f + (gazeY * 0.2f)

        when (state) {
            RobotState.SPEAKING -> {
                drawRoundRect(
                    color = eyeColor,
                    topLeft = Offset(mouthCenterX - 55f, mouthCenterY - (mouthOpen / 2f)),
                    size = Size(110f, mouthOpen),
                    cornerRadius = CornerRadius(30f, 30f)
                )
            }
            RobotState.DIZZY -> {
                drawCircle(color = eyeColor, radius = 26f, center = Offset(mouthCenterX, mouthCenterY), style = Stroke(width = 12f))
            }
            RobotState.SLEEPING -> {
                drawLine(
                    color = eyeColor,
                    start = Offset(mouthCenterX - 30f, mouthCenterY),
                    end = Offset(mouthCenterX + 30f, mouthCenterY),
                    strokeWidth = 10f
                )
            }
            else -> {
                drawArc(
                    color = eyeColor,
                    startAngle = 15f,
                    sweepAngle = 150f,
                    useCenter = false,
                    topLeft = Offset(mouthCenterX - 65f, mouthCenterY - 40f),
                    size = Size(130f, 70f),
                    style = Stroke(width = 14f)
                )
            }
        }
          }
    }
}
