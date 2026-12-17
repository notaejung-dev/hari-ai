package com.example.haribot

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.util.Calendar
import java.util.TimeZone

// 달력 시계 화면 색: 밝은 LCD 느낌 배경에 짙은 회색 글자
private val LCD_TOP = Color(0xFFE4ECF3)
private val LCD_BOTTOM = Color(0xFFC8D5E1)
private val INK = Color(0xFF2E3A46)
private val INK_SOFT = Color(0xFF6B7987)
private val SUN_RED = Color(0xFFD23B3B)
private val SAT_BLUE = Color(0xFF2F6FD0)
// 꺼진 세그먼트: 아주 옅게 비쳐 보이게
private val SEG_OFF = Color(0x142E3A46)

// 듣기가 꺼져 있을 때 보여 주는 탁상 달력 시계. 누르면 onTap(하리 얼굴로 바뀌며 듣기 시작)
@Composable
fun ClockScreen(onTap: () -> Unit) {
    // 1초마다 지금 시각을 새로 읽는다(태블릿 시계, 한국 시간)
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000 - now % 1000)
        }
    }
    val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Seoul")).apply { timeInMillis = now }
    val year = cal.get(Calendar.YEAR)
    val month = cal.get(Calendar.MONTH) + 1
    val today = cal.get(Calendar.DAY_OF_MONTH)
    val h24 = cal.get(Calendar.HOUR_OF_DAY)
    val h12 = if (h24 % 12 == 0) 12 else h24 % 12
    val minute = cal.get(Calendar.MINUTE)
    val second = cal.get(Calendar.SECOND)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(LCD_TOP, LCD_BOTTOM)))
            .clickable { onTap() }
            .padding(horizontal = 32.dp, vertical = 28.dp)
    ) {
        val h = maxHeight
        val density = LocalDensity.current
        // 화면 높이에 맞춰 글자 크기를 정한다
        fun sizeOf(dp: Dp) = with(density) { dp.toSp() }
        val mono = FontFamily.Monospace

        Row(modifier = Modifier.fillMaxSize()) {
            // 왼쪽: 큰 시각과 날짜
            Column(
                modifier = Modifier.weight(0.56f).fillMaxHeight().padding(end = 24.dp),
                verticalArrangement = Arrangement.Center
            ) {
                // 시각: 디지털 시계(7세그먼트) 숫자. 칸 폭에 맞춰 크기를 정해 잘리지 않게 한다
                val timeText = "%2d:%02d".format(h12, minute)
                val dateText = "${year}년 ${month}월 ${today}일 ${arrayOf("일", "월", "화", "수", "목", "금", "토")[cal.get(Calendar.DAY_OF_WEEK) - 1]}요일"
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val availW = maxWidth
                    // 초 숫자는 시각 높이의 0.36배, 그 사이 간격은 0.08배
                    val secRatio = 0.36f
                    val need = SevenSeg.textWidth(timeText) + secRatio * SevenSeg.textWidth("00") + 0.08f
                    val digitH = minOf(h * 0.42f, availW / need)
                    Column {
                        Row(verticalAlignment = Alignment.Bottom) {
                            SevenSegText(timeText, digitH, INK, SEG_OFF)
                            Column(modifier = Modifier.padding(start = digitH * 0.08f)) {
                                Text(
                                    if (h24 < 12) "오전" else "오후", color = INK,
                                    fontSize = sizeOf(digitH * 0.13f), maxLines = 1, softWrap = false,
                                    modifier = Modifier.padding(bottom = digitH * 0.05f)
                                )
                                SevenSegText("%02d".format(second), digitH * secRatio, INK_SOFT, SEG_OFF)
                            }
                        }
                        // 시각과 날짜 사이 가는 선
                        Box(Modifier.fillMaxWidth().padding(vertical = h * 0.03f).height(2.dp).background(INK_SOFT.copy(alpha = 0.5f)))
                        // 날짜도 칸 폭을 넘지 않게 글자 크기를 줄인다(글자 하나 폭을 대략 0.9배로 잡는다)
                        Text(
                            text = dateText, color = INK, maxLines = 1, softWrap = false,
                            fontSize = sizeOf(minOf(h * 0.075f, availW / (dateText.length * 0.9f)))
                        )
                    }
                }
                Text(
                    text = "화면을 누르면 하리가 들어요",
                    color = INK_SOFT, fontSize = sizeOf(h * 0.035f),
                    modifier = Modifier.padding(top = h * 0.03f)
                )
            }
            // 가운데 세로 선
            Box(Modifier.fillMaxHeight().width(2.dp).background(INK_SOFT.copy(alpha = 0.5f)))
            // 오른쪽: 이번 달 달력
            MonthCalendar(year, month, today, h, Modifier.weight(0.44f).fillMaxHeight().padding(start = 24.dp)) { sizeOf(it) }
        }
    }
}

// 이번 달 달력: 일요일 빨강, 토요일 파랑, 공휴일 빨강, 오늘은 네모로 표시
@Composable
private fun MonthCalendar(
    year: Int, month: Int, today: Int, h: Dp, modifier: Modifier,
    sizeOf: (Dp) -> androidx.compose.ui.unit.TextUnit
) {
    val cells = HariText.monthCells(year, month)
    val rows = cells.chunked(7)
    val cellFont = sizeOf(h * (if (rows.size > 5) 0.065f else 0.075f))
    Column(modifier = modifier, verticalArrangement = Arrangement.SpaceEvenly) {
        // 요일 머리: 일요일·토요일은 색 칸 안에 흰 글자
        Row(Modifier.fillMaxWidth()) {
            listOf("일", "월", "화", "수", "목", "금", "토").forEachIndexed { i, name ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    val bg = when (i) { 0 -> SUN_RED; 6 -> SAT_BLUE; else -> Color.Transparent }
                    Text(
                        name,
                        color = if (i == 0 || i == 6) Color.White else INK,
                        fontSize = sizeOf(h * 0.055f), fontWeight = FontWeight.Bold,
                        modifier = Modifier.background(bg).padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }
        rows.forEach { week ->
            Row(Modifier.fillMaxWidth()) {
                week.forEachIndexed { i, day ->
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        if (day != null) {
                            val color = when {
                                i == 0 || HariText.isFixedHoliday(month, day) -> SUN_RED
                                i == 6 -> SAT_BLUE
                                else -> INK
                            }
                            val mark = if (day == today) Modifier.border(2.dp, INK) else Modifier
                            Text(
                                "$day", color = color, fontFamily = FontFamily.Monospace, fontSize = cellFont,
                                modifier = mark.padding(horizontal = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
