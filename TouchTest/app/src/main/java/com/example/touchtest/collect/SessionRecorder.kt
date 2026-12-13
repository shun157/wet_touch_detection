package com.example.touchtest.collect

import android.content.Context
import android.os.Build
import android.view.MotionEvent
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 1セッションの設定 */
data class SessionConfig(
    val condition: String,
    val note: String,
    val trialCount: Int,
    val targetRadiusDp: Float = 8f,
)

/**
 * 1試行（ターゲット1個）の記録。
 * 時刻はすべて MotionEvent.eventTime と同じ SystemClock.uptimeMillis 基準。
 */
data class TrialRecord(
    val trial: Int,
    val targetX: Float,
    val targetY: Float,
    val areaW: Int,
    val areaH: Int,
    val shownAt: Long,
    var firstDownAt: Long = -1,
    var firstDownX: Float = Float.NaN,
    var firstDownY: Float = Float.NaN,
    var lastUpAt: Long = -1,
    var downCount: Int = 0,
    var maxPointers: Int = 0,
    var valid: Boolean = true,
    /** ターゲット表示時点ですでに触れていた接触の数（水滴など） */
    val carriedContacts: Int = 0,
    /** release = 点の近くの接触が離れて終了 / stuck = 動かない接触が残ったまま終了 / timeout */
    var endedBy: String = "",
    /** 点の近くで最初に触れた DOWN（本命のタップ候補） */
    var hitDownAt: Long = -1,
    var hitDownX: Float = Float.NaN,
    var hitDownY: Float = Float.NaN,
    var hitReleased: Boolean = false,
    /** 点から遠い位置の DOWN 数（誤検出） */
    var ghostDowns: Int = 0,
)

/**
 * セッションのデータをファイルに書き出す。
 *
 * <externalFilesDir>/sessions/<sessionId>/
 *   meta.json   … 端末情報・条件
 *   trials.csv  … 試行ごとの正解座標（ターゲット）と要約
 *   events.csv  … 生の MotionEvent（全ポインタ・履歴サンプル込み）
 */
class SessionRecorder(context: Context, private val config: SessionConfig) {

    val sessionId: String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val dir: File = File(sessionsRoot(context), sessionId).apply { mkdirs() }

    private val eventsWriter = BufferedWriter(FileWriter(File(dir, "events.csv")))
    private val trials = mutableListOf<TrialRecord>()
    private var seq = 0L
    private var closed = false

    val validTrialCount: Int get() = trials.count { it.valid }

    init {
        writeMeta(context)
        eventsWriter.write(EVENT_HEADER)
        eventsWriter.newLine()
    }

    /** MotionEvent を丸ごと記録する（履歴サンプル → 現在値の順） */
    fun logEvent(ev: MotionEvent, trial: Int) {
        if (closed) return
        val s = seq++
        val n = ev.pointerCount
        val toolTypes = IntArray(n) { ev.getToolType(it) }

        for (h in 0 until ev.historySize) {
            val t = ev.getHistoricalEventTime(h)
            for (p in 0 until n) {
                writeRow(
                    s, trial, t, "MOVE", -1, n, p, ev.getPointerId(p), true,
                    ev.getHistoricalX(p, h), ev.getHistoricalY(p, h),
                    ev.getHistoricalTouchMajor(p, h), ev.getHistoricalTouchMinor(p, h),
                    ev.getHistoricalToolMajor(p, h), ev.getHistoricalToolMinor(p, h),
                    ev.getHistoricalOrientation(p, h), ev.getHistoricalPressure(p, h),
                    ev.getHistoricalSize(p, h), toolTypes[p], ev.flags,
                )
            }
        }

        val masked = ev.actionMasked
        val actionPointerId = when (masked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP,
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP ->
                ev.getPointerId(ev.actionIndex)
            else -> -1
        }
        val name = actionName(masked)
        for (p in 0 until n) {
            writeRow(
                s, trial, ev.eventTime, name, actionPointerId, n, p, ev.getPointerId(p), false,
                ev.getX(p), ev.getY(p),
                ev.getTouchMajor(p), ev.getTouchMinor(p),
                ev.getToolMajor(p), ev.getToolMinor(p),
                ev.getOrientation(p), ev.getPressure(p),
                ev.getSize(p), toolTypes[p], ev.flags,
            )
        }
    }

    fun addTrial(t: TrialRecord) {
        if (closed) return
        trials += t
        flush()
    }

    /** 直近の有効な試行を無効にする。無効にした試行を返す */
    fun discardLast(): TrialRecord? {
        if (closed) return null
        val t = trials.lastOrNull { it.valid } ?: return null
        t.valid = false
        flush()
        return t
    }

    fun close() {
        if (closed) return
        flush()
        eventsWriter.close()
        closed = true
    }

    private fun flush() {
        eventsWriter.flush()
        // trials.csv は小さいので毎回書き直す（valid フラグを更新するため）
        File(dir, "trials.csv").bufferedWriter().use { w ->
            w.write(TRIAL_HEADER); w.newLine()
            for (t in trials) {
                val dx = t.firstDownX - t.targetX
                val dy = t.firstDownY - t.targetY
                w.write(
                    listOf(
                        t.trial, if (t.valid) 1 else 0, config.condition,
                        t.targetX, t.targetY, t.areaW, t.areaH,
                        t.shownAt, t.firstDownAt, t.lastUpAt,
                        t.firstDownX, t.firstDownY, dx, dy,
                        t.downCount, t.maxPointers, t.carriedContacts, t.endedBy,
                        t.hitDownAt, t.hitDownX, t.hitDownY,
                        t.hitDownX - t.targetX, t.hitDownY - t.targetY, t.ghostDowns,
                    ).joinToString(",")
                )
                w.newLine()
            }
        }
    }

    private fun writeRow(
        seq: Long, trial: Int, t: Long, action: String, actionPointerId: Int,
        pointerCount: Int, index: Int, pointerId: Int, historical: Boolean,
        x: Float, y: Float, touchMajor: Float, touchMinor: Float,
        toolMajor: Float, toolMinor: Float, orientation: Float, pressure: Float,
        size: Float, toolType: Int, flags: Int,
    ) {
        val sb = StringBuilder(160)
        sb.append(seq).append(',').append(trial).append(',').append(t).append(',')
            .append(action).append(',').append(actionPointerId).append(',')
            .append(pointerCount).append(',').append(index).append(',').append(pointerId).append(',')
            .append(if (historical) 1 else 0).append(',')
            .append(x).append(',').append(y).append(',')
            .append(touchMajor).append(',').append(touchMinor).append(',')
            .append(toolMajor).append(',').append(toolMinor).append(',')
            .append(orientation).append(',').append(pressure).append(',')
            .append(size).append(',').append(toolType).append(',').append(flags)
        eventsWriter.write(sb.toString())
        eventsWriter.newLine()
    }

    private fun writeMeta(context: Context) {
        val dm = context.resources.displayMetrics
        val json = JSONObject().apply {
            put("session_id", sessionId)
            put("started_at", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date()))
            put("condition", config.condition)
            put("note", config.note)
            put("trial_count", config.trialCount)
            put("target_radius_dp", config.targetRadiusDp.toDouble())
            put("device", JSONObject().apply {
                put("manufacturer", Build.MANUFACTURER)
                put("model", Build.MODEL)
                put("sdk_int", Build.VERSION.SDK_INT)
                put("width_px", dm.widthPixels)
                put("height_px", dm.heightPixels)
                put("density", dm.density.toDouble())
                put("xdpi", dm.xdpi.toDouble())
                put("ydpi", dm.ydpi.toDouble())
            })
            put("time_base", "SystemClock.uptimeMillis (MotionEvent.eventTime)")
            put("coordinates", "px, collection view local (fullscreen)")
        }
        File(dir, "meta.json").writeText(json.toString(2))
    }

    companion object {
        const val EVENT_HEADER =
            "seq,trial,t_ms,action,action_pointer_id,pointer_count,pointer_index,pointer_id,historical," +
                "x,y,touch_major,touch_minor,tool_major,tool_minor,orientation,pressure,size,tool_type,flags"
        const val TRIAL_HEADER =
            "trial,valid,condition,target_x,target_y,area_w,area_h,shown_at,first_down_at,last_up_at," +
                "first_down_x,first_down_y,dx,dy,down_count,max_pointers,carried_contacts,ended_by," +
                "hit_down_at,hit_down_x,hit_down_y,hit_dx,hit_dy,ghost_downs"

        fun sessionsRoot(context: Context): File =
            File(context.getExternalFilesDir(null) ?: context.filesDir, "sessions")

        fun listSessions(context: Context): List<File> =
            sessionsRoot(context).listFiles()?.filter { it.isDirectory }?.sortedBy { it.name } ?: emptyList()

        private fun actionName(masked: Int): String = when (masked) {
            MotionEvent.ACTION_DOWN -> "DOWN"
            MotionEvent.ACTION_UP -> "UP"
            MotionEvent.ACTION_MOVE -> "MOVE"
            MotionEvent.ACTION_CANCEL -> "CANCEL"
            MotionEvent.ACTION_POINTER_DOWN -> "POINTER_DOWN"
            MotionEvent.ACTION_POINTER_UP -> "POINTER_UP"
            else -> "A$masked"
        }
    }
}
