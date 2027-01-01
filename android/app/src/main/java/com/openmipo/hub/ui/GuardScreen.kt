package com.openmipo.hub.ui

import android.app.Activity
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openmipo.hub.R
import com.openmipo.hub.core.GuardClockFormatter
import com.openmipo.hub.core.NightDimPolicy
import com.openmipo.hub.core.PixelShiftCalculator
import com.openmipo.hub.core.WatcherConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Milestone 1.4 Living-Room Guard Screen (`GUARD_SCREEN`):
 * - Pure #000000 OLED background with 5-minute pixel shift to prevent burn-in.
 * - Zero technical/status badges on the clock face (thermal/pause/restart live in LAN Web Admin).
 * - Automatic night dimming via ambient light sensor (graceful time-schedule fallback).
 * - Full-screen centered clock layout (+18% scale) in portrait phones and landscape phones/tablets.
 * - Hidden exit: long-press top-left corner for 3 seconds (no PIN prompt).
 */
@Composable
fun GuardScreen(
    config: WatcherConfig,
    onUnlockAdmin: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    // Keep bedside clock steady when used as Default Home Launcher (long-press top-left 3s to exit)
    BackHandler(enabled = true) { }

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var ambientLux by remember { mutableStateOf<Float?>(null) }

    var adminHoldProgress by remember { mutableFloatStateOf(0f) }

    // 1s live clock ticker
    LaunchedEffect(Unit) {
        while (isActive) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    // Prefer Sensor.TYPE_LIGHT; fall back cleanly to time schedule if absent
    DisposableEffect(context) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val lightSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)
        val listener = if (lightSensor != null) {
            object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent?) {
                    val lux = event?.values?.firstOrNull()
                    if (lux != null && lux >= 0f) {
                        ambientLux = lux
                    }
                }
                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            }
        } else {
            null
        }
        if (lightSensor != null && listener != null) {
            sensorManager.registerListener(listener, lightSensor, SensorManager.SENSOR_DELAY_NORMAL)
        }
        onDispose {
            if (listener != null) {
                sensorManager.unregisterListener(listener)
            }
        }
    }

    val cal = remember(nowMs) { Calendar.getInstance().apply { timeInMillis = nowMs } }
    val hourOfDay = cal.get(Calendar.HOUR_OF_DAY)
    val isDimmed = NightDimPolicy.shouldDim(
        ambientLux = ambientLux,
        hourOfDay = hourOfDay,
        nightStartHour = config.nightDimStartHour,
        nightEndHour = config.nightDimEndHour,
    )

    // Adjust window brightness softly at night and restore default on exit
    DisposableEffect(context, isDimmed) {
        val window = (context as? Activity)?.window
        if (window != null) {
            val lp = window.attributes
            lp.screenBrightness = if (isDimmed) 0.03f else -1f
            window.attributes = lp
        }
        onDispose {
            if (window != null) {
                val lp = window.attributes
                lp.screenBrightness = -1f
                window.attributes = lp
            }
        }
    }

    val fiveMinBucket = (nowMs / 300_000L).toInt()
    val (shiftXDp, shiftYDp) = PixelShiftCalculator.offsetDp(fiveMinBucket)
    val shiftPx = with(density) {
        IntOffset(shiftXDp.dp.roundToPx(), shiftYDp.dp.roundToPx())
    }
    val animatedShift by animateIntOffsetAsState(
        targetValue = shiftPx,
        animationSpec = tween(durationMillis = 800),
        label = "oledPixelShift",
    )

    val displayLocale = remember(config.appLanguage) {
        if (config.appLanguage.isNotBlank()) Locale.forLanguageTag(config.appLanguage) else Locale.getDefault()
    }
    val isChinese = displayLocale.language.startsWith("zh")
    val dayOfWeekText = remember(nowMs, displayLocale) {
        SimpleDateFormat("EEEE", displayLocale).format(Date(nowMs))
            .replaceFirstChar { it.titlecase(displayLocale) }
    }
    val periodText = when (hourOfDay) {
        in 5..11 -> stringResource(R.string.period_morning)
        in 12..17 -> stringResource(R.string.period_afternoon)
        in 18..21 -> stringResource(R.string.period_evening)
        else -> stringResource(R.string.period_night)
    }
    val dateText = remember(nowMs, displayLocale, isChinese) {
        SimpleDateFormat(if (isChinese) "M月d日" else "MMMM d, yyyy", displayLocale).format(Date(nowMs))
    }
    val clockText = remember(nowMs) {
        SimpleDateFormat("h:mm", Locale.US).format(Date(nowMs))
    }
    val amPmText = remember(nowMs) {
        SimpleDateFormat("a", Locale.US).format(Date(nowMs))
    }

    val primaryTextColor = if (isDimmed) Color(0xFFB33939) else Color(0xFFF5F5F5)
    val secondaryTextColor = if (isDimmed) Color(0xFF7D2A2A) else Color(0xFFB0B8C1)

    val scaleMultiplier = 1.18f

    val holdManageText = stringResource(R.string.clock_hold_manage)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        val isLandscape = maxWidth > maxHeight
        val minDim = minOf(maxWidth.value, maxHeight.value)
        val clockSp = (if (isLandscape) minDim * 0.30f else minDim * 0.25f) * scaleMultiplier
        val amPmSp = (clockSp * 0.24f).coerceAtLeast(18f)
        val periodSp = (if (isLandscape) minDim * 0.080f else minDim * 0.068f) * scaleMultiplier
        val dateSp = (periodSp * 0.56f).coerceAtLeast(15f)

        // Main OLED-shifted clock layout (zero status clutter)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .offset { animatedShift }
                .padding(horizontal = 24.dp, vertical = if (isLandscape) 20.dp else 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(if (isLandscape) 6.dp else 10.dp),
                ) {
                    Text(
                        text = "$dayOfWeekText · $periodText",
                        color = primaryTextColor,
                        fontSize = periodSp.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        lineHeight = (periodSp * 1.18f).sp,
                    )
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = clockText,
                            color = primaryTextColor,
                            fontSize = clockSp.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = (clockSp * 1.02f).sp,
                        )
                        Text(
                            text = amPmText,
                            color = secondaryTextColor,
                            fontSize = amPmSp.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 8.dp, bottom = (clockSp * 0.14f).dp),
                        )
                    }
                    Text(
                        text = dateText,
                        color = secondaryTextColor,
                        fontSize = dateSp.sp,
                        fontWeight = FontWeight.Normal,
                    )
                }
            }
        }

        // Subtle Mipo companion medallion (moves with OLED pixel shift; very dim at night)
        Image(
            painter = painterResource(id = R.drawable.mipo_nav_icon),
            contentDescription = "Mipo",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .offset { animatedShift }
                .padding(top = 18.dp, end = 18.dp)
                .size(34.dp)
                .alpha(if (isDimmed) 0.18f else 0.68f),
        )

        // Visible subtle top-left lock handle: long-press 2 seconds to return to management
        val lockBg = if (isDimmed) Color(0xFF211212).copy(alpha = 0.72f) else Color(0xFF1E1C1A).copy(alpha = 0.86f)
        val lockBorder = if (isDimmed) Color(0xFF5A2525) else Color(0xFF3E3A35)
        val lockFg = if (isDimmed) Color(0xFF9C4747) else Color(0xFFD0C8BE)
        Surface(
            color = lockBg,
            shape = RoundedCornerShape(999.dp),
            border = BorderStroke(1.dp, lockBorder),
            modifier = Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .offset { animatedShift }
                .padding(top = 16.dp, start = 16.dp)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = {
                            val job = scope.launch {
                                val start = System.currentTimeMillis()
                                val durationMs = 2000L
                                while (isActive) {
                                    val p = ((System.currentTimeMillis() - start).toFloat() / durationMs).coerceIn(0f, 1f)
                                    adminHoldProgress = p
                                    if (p >= 1f) {
                                        adminHoldProgress = 0f
                                        onUnlockAdmin()
                                        break
                                    }
                                    delay(32L)
                                }
                            }
                            tryAwaitRelease()
                            job.cancel()
                            adminHoldProgress = 0f
                        },
                    )
                },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Box(
                    modifier = Modifier.size(20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "🔒", fontSize = 12.sp)
                    if (adminHoldProgress > 0f) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawArc(
                                color = Color(0xFF6EE7B7),
                                startAngle = -90f,
                                sweepAngle = 360f * adminHoldProgress,
                                useCenter = false,
                                topLeft = Offset(1f, 1f),
                                size = Size(size.width - 2f, size.height - 2f),
                                style = Stroke(width = 2.6f, cap = StrokeCap.Round),
                            )
                        }
                    }
                }
                Text(
                    text = holdManageText,
                    color = lockFg,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }

}
