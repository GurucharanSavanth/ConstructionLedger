package com.constructioncost.nativeapp.ui

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.constructioncost.nativeapp.domain.typedDate
import java.util.Date
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay

/** The phone's clock, the time since it was switched on, and which start of the phone that is; blank when it does not say. */
internal data class TimerClock(val wall: Long, val elapsed: Long = 0, val boot: String = "") {
    companion object {
        fun now(context: Context) = TimerClock(System.currentTimeMillis(), SystemClock.elapsedRealtime(),
            Settings.Global.getString(context.contentResolver, Settings.Global.BOOT_COUNT).orEmpty())
    }
}

/**
 * Seconds since the timer was last started, 0 while it is stopped. The phone's clock can be corrected meanwhile, so it
 * only counts after a restart of the phone, and for a timer started before the other two values were kept.
 */
internal fun timerRan(draft: EntryDraft, now: TimerClock): Long {
    val started = draft.get("timerStarted").toLongOrNull() ?: return 0
    val elapsed = draft.get("timerElapsed").toLongOrNull()?.takeIf { now.boot.isNotBlank() && draft.get("timerBoot") == now.boot }
    return ((if (elapsed != null) now.elapsed - elapsed else now.wall - started) / 1000).coerceAtLeast(0)
}

/** Work done on site: notes and a timer. It posts no cost and no cash. */
@Composable
internal fun WorkLogForm(form: PayContext) {
    val draft = form.draft
    val context = LocalContext.current
    var review by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(TimerClock.now(context)) }
    // The start time is part of the saved draft, so the clock runs on while the app is closed.
    val started = draft.get("timerStarted").toLongOrNull()
    val stored = draft.get("timerSeconds").toLongOrNull() ?: 0
    LaunchedEffect(started) { while (started != null) { now = TimerClock.now(context); delay(1000) } }
    val seconds = stored + timerRan(draft, now)
    fun check() {
        try {
            typedDate(draft.date)
            require(draft.get("description").isNotBlank()) { "Enter a description." }
            form.vm.pauseTimerForReview()
            review = true
        } catch (error: Exception) { form.vm.showError(error.message ?: "Check the amount and date.") }
    }

    val slip = workSlip(seconds, draft.get("description"), longDateWords(draft.date), draft.get("note"), form.editing)

    PayScaffold(form, listOf(SaveFigure(MoneyKind.PLAN, "No cost, no cash")),
        reviewEnabled = true, review = ::check, live = slip) {
        item(key = "timer") {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                val state = when {
                    // After a pause the start time is only the latest stretch's, so it is not offered as "since".
                    started != null && stored == 0L -> "since ${DateFormat.getTimeFormat(context).format(Date(started))}"
                    started != null -> "running"
                    seconds > 0 -> "stopped"
                    else -> "not started"
                }
                TimerDial(seconds, state)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({
                        if (started == null) {
                            val start = TimerClock.now(context)
                            form.change("timerElapsed", start.elapsed.toString()); form.change("timerBoot", start.boot)
                            form.change("timerStarted", start.wall.toString())
                        } else {
                            form.change("timerSeconds", seconds.toString()); form.change("timerStarted", "")
                            form.change("note", timedNote(draft.get("note"), seconds))
                        }
                    }, Modifier.widthIn(min = 180.dp).heightIn(min = 56.dp), colors = ButtonDefaults.buttonColors(
                        containerColor = if (started == null) WebColors.blue else WebColors.alertInk, contentColor = Color.White)) {
                        Text(if (started == null) "Start" else "Stop", style = MaterialTheme.typography.titleMedium)
                    }
                    OutlinedButton({
                        form.change("timerStarted", ""); form.change("timerSeconds", "0")
                        form.change("note", timedNote(draft.get("note"), null))
                    }, Modifier.heightIn(min = 56.dp)) {
                        Text("Reset", style = MaterialTheme.typography.titleSmall)
                    }
                }
            }
        }
        item(key = "details") {
            BillCard {
                Field("What was done?", draft.get("description"), { form.change("description", it) })
                DateChips("When", draft.date, { form.change("date", it) })
                Field("Notes", draft.get("note"), { form.change("note", it) }, multiline = true)
            }
        }
        item(key = "caption") {
            Text("The timer keeps running if you close the app. Review stops it.", Modifier.padding(horizontal = 10.dp),
                color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
        }
    }

    if (review) PaySlipDialog(workSlip(draft.get("timerSeconds").toLongOrNull() ?: 0, draft.get("description"), longDateWords(draft.date),
        draft.get("note"), form.editing), form.state.saving, form.state.actionError, { review = false }) {
        form.vm.saveDraft { review = false; form.saved() }
    }
}

/** The running time in a ring of sixty ticks, one lit for each second of the current minute. */
@Composable
private fun TimerDial(seconds: Long, state: String) {
    Box(Modifier.widthIn(max = 250.dp).fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val unit = size.minDimension / 250f
            val centre = Offset(size.width / 2, size.height / 2)
            drawCircle(Color.White, 108 * unit, centre)
            drawCircle(WebColors.settled, 108 * unit, centre, style = Stroke(14 * unit))
            val lit = if (seconds > 0) (seconds % 60).toInt() else -1
            repeat(60) { tick ->
                val angle = tick * PI / 30
                val outer = 94 * unit
                val inner = (if (tick <= lit) 84 else 90) * unit
                drawLine(WebColors.settled.copy(alpha = if (tick <= lit) 1f else .35f),
                    centre + Offset((outer * sin(angle)).toFloat(), (-outer * cos(angle)).toFloat()),
                    centre + Offset((inner * sin(angle)).toFloat(), (-inner * cos(angle)).toFloat()), 3 * unit, StrokeCap.Round)
            }
        }
        Column(Modifier.fillMaxWidth(.58f).semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
            BasicText(clockWords(seconds), style = MaterialTheme.typography.displaySmall.copy(color = WebColors.ink, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center), maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 36.sp))
            Text(state, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        }
    }
}
