package com.example.touchtest

import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.touchtest.collect.CONDITIONS
import com.example.touchtest.collect.CollectionDoneScreen
import com.example.touchtest.collect.CollectionScreen
import com.example.touchtest.collect.CollectionSetup
import com.example.touchtest.collect.SavedSessionsSection
import com.example.touchtest.collect.SessionConfig
import com.example.touchtest.collect.SessionResult
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.touchtest.ui.theme.TouchTestTheme

/**
 * タッチした位置および接触領域に関する情報を保持するデータクラス
 */
data class TouchInfo(
    val id: Int,
    val x: Float,
    val y: Float,
    val major: Float,
    val minor: Float,
    val orientation: Float,
    val pressure: Float
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TouchTestTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    AppRoot()
                }
            }
        }
    }
}

private sealed interface Screen {
    data object Home : Screen
    data object Visualize : Screen
    data class Collecting(val config: SessionConfig, val key: Long = System.nanoTime()) : Screen
    data class Done(val config: SessionConfig, val result: SessionResult) : Screen
}

@Composable
fun AppRoot() {
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    var lastConfig by remember { mutableStateOf(SessionConfig(CONDITIONS[0], "", 50)) }

    when (val s = screen) {
        Screen.Home -> HomeScreen(
            initialConfig = lastConfig,
            onVisualize = { screen = Screen.Visualize },
            onStart = { lastConfig = it; screen = Screen.Collecting(it) },
        )
        Screen.Visualize -> {
            BackHandler { screen = Screen.Home }
            TouchCanvasScreen()
        }
        is Screen.Collecting -> key(s.key) {
            CollectionScreen(s.config) { result -> screen = Screen.Done(s.config, result) }
        }
        is Screen.Done -> {
            BackHandler { screen = Screen.Home }
            CollectionDoneScreen(
                result = s.result,
                onAgain = { screen = Screen.Collecting(s.config) },
                onHome = { screen = Screen.Home },
            )
        }
    }
}

@Composable
fun HomeScreen(
    initialConfig: SessionConfig,
    onVisualize: () -> Unit,
    onStart: (SessionConfig) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("TouchTest", style = MaterialTheme.typography.headlineMedium)
        OutlinedButton(onClick = onVisualize, modifier = Modifier.fillMaxWidth()) {
            Text("タッチ可視化")
        }
        HorizontalDivider()
        Text("データ収集", style = MaterialTheme.typography.titleLarge)
        Text(
            "ランダムな位置に出る黄色い点の中心をタップしてください。指を離してから約0.3秒後に次の点が出ます。",
            style = MaterialTheme.typography.bodySmall,
        )
        CollectionSetup(initial = initialConfig, onStart = onStart)
        SavedSessionsSection()
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TouchCanvasScreen() {
    val touchPoints = remember { mutableStateListOf<TouchInfo>() }
    val textMeasurer = rememberTextMeasurer()

    // 各ポインター（指）識別用のカラーリスト
    val colors = listOf(
        Color(0xFFE53935), // 赤
        Color(0xFF1E88E5), // 青
        Color(0xFF43A047), // 緑
        Color(0xFFFB8C00), // オレンジ
        Color(0xFF8E24AA), // 紫
        Color(0xFF00ACC1)  // シアン
    )

    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInteropFilter { event ->
                    touchPoints.clear()
                    val actionMasked = event.actionMasked

                    // 指が離れた(UP)・キャンセルでない場合、有効な全ポインターを取得
                    if (actionMasked != MotionEvent.ACTION_UP && actionMasked != MotionEvent.ACTION_CANCEL) {
                        val upIndex = if (actionMasked == MotionEvent.ACTION_POINTER_UP) event.actionIndex else -1
                        val pointerCount = event.pointerCount

                        for (p in 0 until pointerCount) {
                            if (p == upIndex) continue

                            val pointerId = event.getPointerId(p)
                            val x = event.getX(p)
                            val y = event.getY(p)
                            val major = event.getTouchMajor(p) // 接触面の長軸
                            val minor = event.getTouchMinor(p) // 接触面の短軸
                            val orientation = event.getOrientation(p) // 接触面の傾き角度(ラジアン)
                            val pressure = event.getPressure(p) // タッチ圧力

                            touchPoints.add(
                                TouchInfo(
                                    id = pointerId,
                                    x = x,
                                    y = y,
                                    major = major,
                                    minor = minor,
                                    orientation = orientation,
                                    pressure = pressure
                                )
                            )
                        }
                    }
                    true
                }
        ) {
            // 1. 背景グリッドの描画
            val gridSpacing = 100f
            var gx = 0f
            while (gx < size.width) {
                drawLine(
                    color = Color.LightGray.copy(alpha = 0.2f),
                    start = Offset(gx, 0f),
                    end = Offset(gx, size.height),
                    strokeWidth = 1f
                )
                gx += gridSpacing
            }
            var gy = 0f
            while (gy < size.height) {
                drawLine(
                    color = Color.LightGray.copy(alpha = 0.2f),
                    start = Offset(0f, gy),
                    end = Offset(size.width, gy),
                    strokeWidth = 1f
                )
                gy += gridSpacing
            }

            // 2. 各タッチ位置および範囲の描画
            touchPoints.forEach { touch ->
                val color = colors[touch.id % colors.size]

                // major / minor がデバイス未対応等で0または極小の場合のフォールバックサイズ
                val effectiveMajor = if (touch.major > 5f) touch.major else 120f
                val effectiveMinor = if (touch.minor > 5f) touch.minor else 120f

                // 傾き角度（ラジアンから度に変換）
                val degrees = Math.toDegrees(touch.orientation.toDouble()).toFloat()

                // 接触領域（楕円）の描画
                rotate(degrees = degrees, pivot = Offset(touch.x, touch.y)) {
                    // 半透明の塗りつぶし
                    drawOval(
                        color = color.copy(alpha = 0.25f),
                        topLeft = Offset(
                            touch.x - effectiveMinor / 2f,
                            touch.y - effectiveMajor / 2f
                        ),
                        size = Size(effectiveMinor, effectiveMajor)
                    )

                    // 外枠線
                    drawOval(
                        color = color,
                        topLeft = Offset(
                            touch.x - effectiveMinor / 2f,
                            touch.y - effectiveMajor / 2f
                        ),
                        size = Size(effectiveMinor, effectiveMajor),
                        style = Stroke(width = 3.dp.toPx())
                    )
                }

                // 中心点マーカー（十字キーと中央の丸）
                val crossSize = 16.dp.toPx()
                drawLine(
                    color = color,
                    start = Offset(touch.x - crossSize, touch.y),
                    end = Offset(touch.x + crossSize, touch.y),
                    strokeWidth = 2.dp.toPx()
                )
                drawLine(
                    color = color,
                    start = Offset(touch.x, touch.y - crossSize),
                    end = Offset(touch.x, touch.y + crossSize),
                    strokeWidth = 2.dp.toPx()
                )
                drawCircle(
                    color = Color.White,
                    radius = 3.dp.toPx(),
                    center = Offset(touch.x, touch.y)
                )
                /*
                // 圧力 (Pressure) インジケーター（圧力が強いほど円が大きくなる）
                val pressureRadius = (16 + touch.pressure * 30).dp.toPx()
                drawCircle(
                    color = color.copy(alpha = 0.5f),
                    radius = pressureRadius,
                    center = Offset(touch.x, touch.y),
                    style = Stroke(width = 1.5.dp.toPx())
                )

                 */

                // タッチ情報のテキストラベルの描画
                val infoText = "ID:${touch.id}\n" +
                        "X: ${touch.x.toInt()}, Y: ${touch.y.toInt()}\n" +
                        "Major: ${touch.major.toInt()}, Minor: ${touch.minor.toInt()}\n" +
                        "Pressure: ${"%.2f".format(touch.pressure)}"

                val textLayoutResult = textMeasurer.measure(
                    text = infoText,
                    style = TextStyle(
                        color = Color.White,
                        fontSize = 11.sp
                    )
                )

                // テキストを表示する位置（タッチ範囲と重ならないよう右下方向へオフセット）
                val textX = touch.x + (effectiveMinor / 2f) + 16f
                val textY = touch.y - (textLayoutResult.size.height / 2f)

                // テキスト背景
                drawRect(
                    color = Color.Black.copy(alpha = 0.7f),
                    topLeft = Offset(textX - 8f, textY - 4f),
                    size = Size(
                        textLayoutResult.size.width + 16f,
                        textLayoutResult.size.height + 8f
                    )
                )

                drawText(
                    textLayoutResult = textLayoutResult,
                    topLeft = Offset(textX, textY)
                )
            }
        }

        // 上部ステータスパネル
        Column(
            modifier = Modifier
                .padding(top = 40.dp, start = 16.dp, end = 16.dp)
                .background(
                    color = Color.Black.copy(alpha = 0.75f),
                    shape = RoundedCornerShape(12.dp)
                )
                .padding(12.dp)
        ) {
            Text(
                text = "タッチ領域可視化テスト",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "画面上をタッチ・スワイプすると、接触面の楕円・中心座標・圧力をリアルタイム描画します。",
                style = MaterialTheme.typography.bodySmall,
                color = Color.LightGray
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "現在のタッチ数: ${touchPoints.size}",
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFFFD54F)
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
fun TouchCanvasScreenPreview() {
    TouchTestTheme {
        TouchCanvasScreen()
    }
}
