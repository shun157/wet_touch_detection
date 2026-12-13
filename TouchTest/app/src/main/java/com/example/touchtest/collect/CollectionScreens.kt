package com.example.touchtest.collect

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

val CONDITIONS = listOf("乾燥", "水滴少", "水滴多", "水膜", "濡れた指", "その他")
val TRIAL_COUNTS = listOf(20, 50, 100, 200)

data class SessionResult(val dir: File, val validTrials: Int)

// ---------------------------------------------------------------- 設定（ホーム画面の一部）

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CollectionSetup(
    initial: SessionConfig,
    onStart: (SessionConfig) -> Unit,
) {
    var condition by remember { mutableStateOf(initial.condition) }
    var note by remember { mutableStateOf(initial.note) }
    var count by remember { mutableIntStateOf(initial.trialCount) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("画面の状態", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CONDITIONS.forEach { c ->
                FilterChip(selected = condition == c, onClick = { condition = c }, label = { Text(c) })
            }
        }
        Text("試行回数", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TRIAL_COUNTS.forEach { n ->
                FilterChip(selected = count == n, onClick = { count = n }, label = { Text("$n") })
            }
        }
        OutlinedTextField(
            value = note,
            onValueChange = { note = it },
            label = { Text("メモ（指・持ち方など）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = { onStart(SessionConfig(condition, note.trim(), count)) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("収集開始") }
    }
}

// ---------------------------------------------------------------- 収集中

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun CollectionScreen(config: SessionConfig, onDone: (SessionResult) -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val recorder = remember { SessionRecorder(context.applicationContext, config) }
    val controller = remember { CollectionController(recorder, config, density) }
    val latestOnDone by rememberUpdatedState(onDone)

    ImmersiveMode()
    DisposableEffect(controller) { onDispose { controller.end() } }
    LaunchedEffect(controller.finished) {
        if (controller.finished) latestOnDone(SessionResult(recorder.dir, recorder.validTrialCount))
    }
    BackHandler { controller.end() }

    val targetRadius = config.targetRadiusDp * density

    Box(Modifier.fillMaxSize().background(Color(0xFF101214))) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { controller.onAreaSize(it.width, it.height) }
                .pointerInteropFilter { controller.onMotionEvent(it) }
        ) {
            controller.target?.let { t ->
                drawCircle(Color(0xFFFFD54F), radius = targetRadius * 3f, center = t, style = Stroke(2f))
                drawCircle(Color(0xFFFFD54F), radius = targetRadius, center = t)
                drawLine(Color.Black, Offset(t.x - targetRadius, t.y), Offset(t.x + targetRadius, t.y), 2f)
                drawLine(Color.Black, Offset(t.x, t.y - targetRadius), Offset(t.x, t.y + targetRadius), 2f)
            }
            controller.touchMarks.forEach { mark ->
                val m = mark.pos
                val r = 6.dp.toPx()
                // 水色 = 点の近くの反応 / 赤 = 遠くの誤検出
                val c = if (mark.nearTarget) Color(0xFF4FC3F7) else Color(0xFFEF5350)
                drawLine(c, Offset(m.x - r, m.y - r), Offset(m.x + r, m.y + r), 3f)
                drawLine(c, Offset(m.x - r, m.y + r), Offset(m.x + r, m.y - r), 3f)
            }
        }

        // 上部バー（ここはターゲットが出ない領域）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "${controller.completed} / ${config.trialCount}   ${config.condition}",
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    "接触中: ${controller.contactsDown}",
                    color = if (controller.contactsDown > 0) Color(0xFFFFB74D) else Color.Gray,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            FilledTonalButton(onClick = { controller.undoLast() }) { Text("1つ戻す") }
            OutlinedButton(onClick = { controller.end() }) { Text("終了", color = Color.White) }
        }
    }
}

@Composable
private fun ImmersiveMode() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? Activity)?.window
        val insets = window?.let { WindowCompat.getInsetsController(it, view) }
        insets?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insets?.hide(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = true
        onDispose {
            insets?.show(WindowInsetsCompat.Type.systemBars())
            view.keepScreenOn = false
        }
    }
}

// ---------------------------------------------------------------- 終了画面

@Composable
fun CollectionDoneScreen(result: SessionResult, onAgain: () -> Unit, onHome: () -> Unit) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(24.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("セッション終了", style = MaterialTheme.typography.headlineSmall)
        Text("有効な試行: ${result.validTrials}")
        Text("保存先:\n${result.dir.absolutePath}", style = MaterialTheme.typography.bodySmall)
        Button(onClick = { shareSessions(context, listOf(result.dir)) }, modifier = Modifier.fillMaxWidth()) {
            Text("このセッションを共有（zip）")
        }
        OutlinedButton(onClick = onAgain, modifier = Modifier.fillMaxWidth()) { Text("同じ条件でもう一度") }
        OutlinedButton(onClick = onHome, modifier = Modifier.fillMaxWidth()) { Text("ホームへ") }
    }
}

@Composable
fun SavedSessionsSection() {
    val context = LocalContext.current
    val sessions = remember { SessionRecorder.listSessions(context) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider()
        Text("保存済みセッション: ${sessions.size}（$deviceDirName）", style = MaterialTheme.typography.labelLarge)
        Text(
            SessionRecorder.sessionsRoot(context).absolutePath,
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(4.dp))
        OutlinedButton(
            onClick = { shareSessions(context, sessions) },
            enabled = sessions.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("全セッションを zip で共有") }
    }
}

// ---------------------------------------------------------------- 共有

/** PC 側の data/<メーカー>_<機種>/ と同じ名前（ml/pull.py と揃える） */
val deviceDirName: String =
    "${Build.MANUFACTURER}_${Build.MODEL}".replace(Regex("[^\\w.-]+"), "-")

/**
 * zip の中身は <メーカー>_<機種>/sessions/<セッションID>/... なので、
 * PC の data/ フォルダにそのまま展開すれば機種ごとに振り分けられる。
 */
fun shareSessions(context: Context, dirs: List<File>) {
    if (dirs.isEmpty()) return
    val name = if (dirs.size == 1) "touch_${deviceDirName}_${dirs[0].name}.zip"
    else "touch_${deviceDirName}_${dirs.size}sessions.zip"
    val zip = File(File(context.cacheDir, "exports").apply { mkdirs() }, name)
    ZipOutputStream(zip.outputStream().buffered()).use { out ->
        for (dir in dirs) {
            dir.listFiles()?.filter { it.isFile }?.forEach { f ->
                out.putNextEntry(ZipEntry("$deviceDirName/sessions/${dir.name}/${f.name}"))
                f.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
        }
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", zip)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/zip"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "データを共有"))
}
