package com.example.touchtest.collect

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.random.Random

/**
 * 試行の進行を管理する。
 *
 * 1試行 = ターゲット表示 → 点の近く（ACCEPT_RADIUS_DP 以内）で触れた接触が離れる
 *        → SETTLE_MS 待って点の近くで新たな DOWN がなければ終了。
 *
 * 濡れた画面の誤検出で試行の区切り（= 正解ラベル）がずれないよう、終了判定では
 *  - 点から遠い接触（誤検出として記録だけする）
 *  - ターゲット表示前から触れていた接触
 *  - STUCK_MS 以上まったく動いていない接触（水滴の居座り）
 * を使わない。点の近くで反応がなければ TIMEOUT_MS で打ち切る。
 * 生イベントはすべて記録され、ターゲットが出ていない間は trial = -1 になる。
 */
class CollectionController(
    private val recorder: SessionRecorder,
    private val config: SessionConfig,
    private val density: Float,
) {
    var target by mutableStateOf<Offset?>(null)
        private set
    var completed by mutableIntStateOf(0)
        private set
    var finished by mutableStateOf(false)
        private set
    /** いま画面に触れている接触の数（水滴込み） */
    var contactsDown by mutableIntStateOf(0)
        private set

    /** 今の試行で反応した DOWN 位置（画面表示用） */
    val touchMarks = mutableStateListOf<TouchMark>()

    data class TouchMark(val pos: Offset, val nearTarget: Boolean)

    private class Contact(
        var anchorX: Float, var anchorY: Float, var lastMoveAt: Long,
        var inTrial: Boolean, val near: Boolean,
    )

    private val contacts = HashMap<Int, Contact>()
    private val handler = Handler(Looper.getMainLooper())
    private val rng = Random(System.nanoTime())
    private val acceptRadiusPx = ACCEPT_RADIUS_DP * density
    private var current: TrialRecord? = null
    /** 点の近くの接触の最後の DOWN/UP 時刻 */
    private var lastNearDownUpAt = 0L
    private var nextTrialId = 0
    private var areaW = 0
    private var areaH = 0
    private var started = false
    private val poll = object : Runnable {
        override fun run() {
            checkTrialDone()
            if (current != null) handler.postDelayed(this, POLL_MS)
        }
    }

    fun onAreaSize(w: Int, h: Int) {
        areaW = w
        areaH = h
        if (!started && w > 0 && h > 0) {
            started = true
            handler.postDelayed({ showNext() }, START_DELAY_MS)
        }
    }

    fun onMotionEvent(ev: MotionEvent): Boolean {
        if (finished) return true
        val tr = current
        recorder.logEvent(ev, tr?.trial ?: -1)
        trackContacts(ev, tr)
        contactsDown = contacts.size
        if (tr == null) return true

        tr.maxPointers = max(tr.maxPointers, ev.pointerCount)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = ev.actionIndex
                val x = ev.getX(i)
                val y = ev.getY(i)
                val near = isNearTarget(tr, x, y)
                tr.downCount++
                if (tr.firstDownAt < 0) {
                    tr.firstDownAt = ev.eventTime
                    tr.firstDownX = x
                    tr.firstDownY = y
                }
                if (near) {
                    if (tr.hitDownAt < 0) {
                        tr.hitDownAt = ev.eventTime
                        tr.hitDownX = x
                        tr.hitDownY = y
                    }
                    lastNearDownUpAt = ev.eventTime
                } else {
                    tr.ghostDowns++
                }
                touchMarks += TouchMark(Offset(x, y), near)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                tr.lastUpAt = ev.eventTime
            }
        }
        return true
    }

    private fun isNearTarget(tr: TrialRecord, x: Float, y: Float): Boolean =
        hypot(x - tr.targetX, y - tr.targetY) <= acceptRadiusPx

    private fun trackContacts(ev: MotionEvent, tr: TrialRecord?) {
        val now = ev.eventTime
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = ev.actionIndex
                val x = ev.getX(i)
                val y = ev.getY(i)
                contacts[ev.getPointerId(i)] = Contact(
                    x, y, now, inTrial = tr != null, near = tr != null && isNearTarget(tr, x, y),
                )
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val c = contacts.remove(ev.getPointerId(ev.actionIndex))
                if (c != null && c.inTrial && c.near && tr != null) {
                    tr.hitReleased = true
                    lastNearDownUpAt = now
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (tr != null && contacts.values.any { it.inTrial && it.near }) {
                    tr.hitReleased = true
                    lastNearDownUpAt = now
                }
                contacts.clear()
            }
        }
        if (ev.actionMasked == MotionEvent.ACTION_MOVE) {
            for (p in 0 until ev.pointerCount) {
                val c = contacts[ev.getPointerId(p)] ?: continue
                val x = ev.getX(p)
                val y = ev.getY(p)
                if (abs(x - c.anchorX) > MOVE_EPS_PX || abs(y - c.anchorY) > MOVE_EPS_PX) {
                    c.anchorX = x; c.anchorY = y; c.lastMoveAt = now
                }
            }
        }
    }

    private fun checkTrialDone() {
        val tr = current ?: return
        val now = SystemClock.uptimeMillis()
        // 判定に使うのは「点の近くで、この試行中に触れた」接触だけ。遠くの誤検出は記録のみ。
        val near = contacts.values.filter { it.inTrial && it.near }
        val nearActive = near.count { now - it.lastMoveAt < STUCK_MS }
        val nearStuck = near.size - nearActive
        val settled = now - lastNearDownUpAt >= SETTLE_MS
        val elapsed = now - tr.shownAt

        val endedBy = when {
            (tr.hitReleased || nearStuck > 0) && nearActive == 0 && settled ->
                if (near.isEmpty()) "release" else "stuck"
            elapsed >= TIMEOUT_MS && nearActive == 0 && settled -> "timeout"
            elapsed >= HARD_TIMEOUT_MS -> "timeout"
            else -> return
        }
        tr.endedBy = endedBy
        finishTrial()
    }

    /** 直前の試行をやり直し扱いにする（データは valid=0 で残る） */
    fun undoLast() {
        if (finished) return
        if (recorder.discardLast() != null) completed = max(0, completed - 1)
    }

    /** セッション終了。途中の試行は保存しない */
    fun end() {
        if (finished) return
        handler.removeCallbacksAndMessages(null)
        current = null
        target = null
        recorder.close()
        finished = true
    }

    private fun showNext() {
        if (finished) return
        if (completed >= config.trialCount) {
            end()
            return
        }
        val side = EDGE_MARGIN_DP * density
        val top = TOP_MARGIN_DP * density
        val x = side + rng.nextFloat() * (areaW - 2 * side)
        val y = top + rng.nextFloat() * (areaH - top - side)
        // 表示前から触れているもの（水滴など）は今回の試行の終了判定に使わない
        contacts.values.forEach { it.inTrial = false }
        current = TrialRecord(
            trial = nextTrialId++,
            targetX = x, targetY = y,
            areaW = areaW, areaH = areaH,
            shownAt = SystemClock.uptimeMillis(),
            carriedContacts = contacts.size,
        )
        touchMarks.clear()
        target = Offset(x, y)
        handler.postDelayed(poll, POLL_MS)
    }

    private fun finishTrial() {
        val tr = current ?: return
        recorder.addTrial(tr)
        current = null
        target = null
        completed++
        handler.removeCallbacks(poll)
        handler.postDelayed({ showNext() }, GAP_MS)
    }

    companion object {
        const val ACCEPT_RADIUS_DP = 95f   // 約15mm。これより遠い接触は試行の進行に使わない
        const val TIMEOUT_MS = 5000L       // 点の近くで反応がなければタイムアウト
        const val HARD_TIMEOUT_MS = 10000L // 点の近くで触れ続けていても打ち切る
        const val SETTLE_MS = 300L      // 点の近くの最後の DOWN/UP から試行を締めるまでの待ち
        const val STUCK_MS = 1500L      // これ以上動かない接触は水滴とみなす
        const val MOVE_EPS_PX = 4f
        const val POLL_MS = 50L
        const val GAP_MS = 350L         // 次のターゲットまでの間隔
        const val START_DELAY_MS = 600L
        const val EDGE_MARGIN_DP = 24f
        const val TOP_MARGIN_DP = 96f   // 上部の操作バーを避ける
    }
}
