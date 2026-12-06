package com.aldo.hearth

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ColumnScope
import androidx.glance.layout.Row
import androidx.glance.layout.RowScope
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.time.format.TextStyle as DayNameStyle

/** Little bits of widget state that only matter while you're looking at it. */
object Ui {
    /** Bumped whenever the stored list changes, so the widget re-reads it. */
    val tick = MutableStateFlow(0L)
    /** The chore whose check / cancel screen is up. */
    val selected = MutableStateFlow<String?>(null)
    /** Looking back at a finished list (to undo something). */
    val peek = MutableStateFlow(false)

    fun bump() { tick.value = tick.value + 1 }
    fun reset() { selected.value = null; peek.value = false }

    private const val TIMEOUT = "hearth-ui-timeout"

    /**
     * Nothing is left hanging: a check / cancel goes back to the list after 10 seconds, and a
     * look back goes back to "Enjoy your day" after 30. Call after every tap that
     * changes what's showing; on the plain list it just calls the wait off.
     */
    fun armTimeout(context: Context) {
        val wm = WorkManager.getInstance(context)
        val seconds = when {
            selected.value != null -> 10L
            peek.value -> 30L
            else -> 0L
        }
        if (seconds == 0L) {
            wm.cancelUniqueWork(TIMEOUT)
        } else {
            wm.enqueueUniqueWork(
                TIMEOUT, ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<UiTimeoutWorker>().setInitialDelay(seconds, TimeUnit.SECONDS).build(),
            )
        }
    }
}

/** The wait from [Ui.armTimeout] ran out with nothing tapped. */
class UiTimeoutWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Ui.reset()
        ChoresWidget.redraw(applicationContext)
        return Result.success()
    }
}

/** What the widget should show right now, worked out from the store and the clock. */
data class WidgetView(val ready: Boolean, val day: Day?, val error: String?, val baseUrl: String) {
    companion object {
        fun read(context: Context): WidgetView {
            val store = Store(context)
            val stored = store.day()
            // After 4 AM the stored list belongs to yesterday, unless it was fetched after this
            // morning's turnover and the house still said so (phone and house clocks disagree).
            val current = stored?.takeIf {
                it.date == HouseDay.today().toString() || it.fetchedAt >= HouseDay.startedAt()
            }
            return WidgetView(store.ready, current, store.lastError, store.baseUrl)
        }
    }
}

class ChoresWidget : GlanceAppWidget() {

    // lay out for the real size: a 2x2 gets short names, a wider widget gets the whole thing
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        Sync.ensureScheduled(context)
        provideContent {
            val tick by Ui.tick.collectAsState()
            val selected by Ui.selected.collectAsState()
            val peek by Ui.peek.collectAsState()
            val view = remember(tick) { WidgetView.read(context) }
            WidgetBody(view, selected, peek)
        }
    }

    companion object {
        /** Re-draw every Hearth widget from what's stored. */
        suspend fun redraw(context: Context) {
            Ui.bump()
            ChoresWidget().updateAll(context)
        }
    }
}

class ChoresWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ChoresWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        Sync.ensureScheduled(context)
        Sync.refreshSoon(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        Sync.cancelAll(context)
    }
}

// ---------------------------------------------------------------- look
//
// Matches the "Hearth widget" design canvas, where a 2x2 is a 212dp square.
//
//  the list                               a chore tapped
//  +-----------------------+---+          +-----------+-----------+
//  | Sunday                |   |          |           |           |
//  | ( ) Kitchen reset     | H |          |     ✓     |     ✗     |
//  | ( ) Change bed sheets | E |          |           |           |
//  | (✓) Fridge cleanout   | A |          +-----------+-----------+
//  |                       | R |
//  |                       | T |   HEARTH lies on its side, reading down:
//  +-----------------------+---+   tip the phone left and it reads normally.

/** Hearth's own Ember colours (public/styles.css). Fixed, so it stays warm whatever the wallpaper. */
private object Ember {
    val card = Color(0xFF2B241E)
    val line = Color(0xFF7D6F60)
    val ink = ColorProvider(Color(0xFFEFE7DA))
    val muted = ColorProvider(Color(0xFFA29684))
    val hearth = Color(0xFFE0764F).toArgb()
}

private val EdgeStart = 16.dp
private val EdgeEnd = 10.dp
private val EdgeBottom = 8.dp
private val TitleTop = 16.dp
private val TitleBottom = 6.dp
private val RingGap = 10.dp
private val StripWidth = 30.dp
private val LineWidth = 1.5.dp

@Composable
private fun isWide() = LocalSize.current.width >= 250.dp

@Composable
private fun WidgetBody(v: WidgetView, selected: String?, peek: Boolean) {
    val picked = v.day?.chores?.firstOrNull { it.key == selected }
    // A square, as drawn: home-screen cells usually run a little taller than wide, so the card
    // is never taller than it is wide and sits centred in its cells. Stretched wide, it fills.
    val size = LocalSize.current
    val square = size.height > size.width
    val cardH = if (square) size.width else size.height
    val card = if (square) GlanceModifier.size(size.width, size.width) else GlanceModifier.fillMaxSize()
    Box(modifier = GlanceModifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Row(
            modifier = card
                .appWidgetBackground()
                .cornerRadius(22.dp)
                .background(Ember.card),
        ) {
            if (picked != null) {
                CheckOrCancel(picked)
            } else {
                ListSide(v, peek, size.width, cardH)
                Line()
                HearthStrip(v.baseUrl)
            }
        }
    }
}

/** The full-height line between the two sides. */
@Composable
private fun Line() {
    Box(modifier = GlanceModifier.width(LineWidth).fillMaxHeight().background(Ember.line)) {}
}

/** The day's name, then the chores, or a few words centred on the card. */
@Composable
private fun RowScope.ListSide(v: WidgetView, peek: Boolean, cardW: Dp, cardH: Dp) {
    val day = v.day
    val side = GlanceModifier.defaultWeight().fillMaxHeight()
    if (day != null && day.chores.isNotEmpty() && (!day.allDone || peek)) {
        Column(modifier = side.padding(start = EdgeStart, end = EdgeEnd, bottom = EdgeBottom)) {
            Title(day, lookingBack = day.allDone)
            ChoreList(day, cardW, cardH, lookingBack = day.allDone)
        }
    } else {
        Box(modifier = side) {
            when {
                !v.ready -> Message(
                    title = "Set up Hearth",
                    sub = "Tap to pick whose phone this is",
                    action = actionStartActivity<MainActivity>(),
                )
                day == null && v.error != null -> Message(
                    title = v.error,
                    sub = "Tap to try again",
                    action = actionRunCallback<RefreshAction>(),
                )
                day == null -> Message(
                    title = "Getting today's chores…",
                    sub = null,
                    action = actionRunCallback<RefreshAction>(),
                )
                day.chores.isEmpty() -> Message(
                    title = "Nothing today",
                    sub = "Go enjoy the house",
                    action = null,
                    bear = true,
                )
                else -> AllDone()
            }
            // drawn last, so it sits on top and keeps its own tap
            Column(modifier = GlanceModifier.fillMaxWidth().padding(start = EdgeStart, end = EdgeEnd)) {
                Title(day, lookingBack = false)
            }
        }
    }
}

/**
 * The day's name. Tap it to check with the house; looking back at a finished list it reads
 * "‹ Sunday" and takes you back to "Enjoy your day". Its padding is part of the tap.
 */
@Composable
private fun Title(day: Day?, lookingBack: Boolean) {
    val name = dayName(day)
    Text(
        titleText(day, lookingBack),
        modifier = GlanceModifier
            .fillMaxWidth()
            .padding(top = TitleTop, bottom = TitleBottom)
            .clickable(actionRunCallback<RefreshAction>())
            .semantics { contentDescription = if (lookingBack) "Back" else "$name, refresh" },
        style = TextStyle(color = Ember.ink, fontSize = 16.sp, fontWeight = FontWeight.Bold),
        maxLines = 1,
    )
}

/** HEARTH on its side down the right edge. Tap it for the full app. */
@Composable
private fun HearthStrip(baseUrl: String) {
    val context = LocalContext.current
    val dm = context.resources.displayMetrics
    val word = remember(dm.density, context.resources.configuration.fontScale) { sidewaysWord(context, "HEARTH") }
    Box(
        modifier = GlanceModifier
            .width(StripWidth)
            .fillMaxHeight()
            .clickable(openHearth(baseUrl))
            .semantics { contentDescription = "Open Hearth" },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider = ImageProvider(word),
            contentDescription = null,
            modifier = GlanceModifier.size((word.width / dm.density).dp, (word.height / dm.density).dp),
        )
    }
}

/** One way to set the list: type size, ring size, and how many lines a name may take. */
private class ListType(val sp: Float, val ring: Dp, val maxLines: Int)

// Largest first. The list takes the first that fits, so a normal day stays full size and
// only a long one gets smaller type (then one line a name). It never scrolls.
private val ListTypes = listOf(
    ListType(14f, 18.dp, 2),
    ListType(13f, 17.dp, 2),
    ListType(12f, 16.dp, 2),
    ListType(12f, 16.dp, 1),
    ListType(11f, 15.dp, 1),
)
private val RowPadMin = 5.dp
private val RowPadMax = 15.dp
// a hair of room held back, so a rounding difference never nudges the last row off the card
private val Slack = 3.dp
// a widget's Column holds at most 10 things
private const val MaxRows = 10

/** How the list will be set: the type, where the ring sits, and each row's height before padding. */
private class ListPlan(val type: ListType, val ringTop: Dp, val rows: List<Dp>) {
    val total: Float get() = rows.sumOf { it.value.toDouble() }.toFloat()
}

/**
 * Every chore on the card at once, never a scroll: roomy rows (about 48dp) for a short list,
 * closer for a long one, and smaller type only when that still isn't enough.
 */
@Composable
private fun ColumnScope.ChoreList(day: Day, cardW: Dp, cardH: Dp, lookingBack: Boolean) {
    val context = LocalContext.current
    val wide = isWide()
    val chores = day.chores.take(MaxRows)
    val names = chores.map { if (wide) it.name else it.shortName }
    val measure = TextMeasure(context)
    val titleH = TitleTop + TitleBottom + measure.height(titleText(day, lookingBack), 16f, cardW, bold = true, maxLines = 1)
    val room = (cardH - titleH - EdgeBottom - Slack).value
    fun planFor(t: ListType): ListPlan {
        val textW = cardW - LineWidth - StripWidth - EdgeStart - EdgeEnd - t.ring - RingGap
        // the ring sits level with a name's first line
        val line = measure.height("Workout", t.sp, textW, maxLines = 1)
        val ringTop = ((line - t.ring) / 2).coerceAtLeast(0.dp)
        return ListPlan(t, ringTop, names.map { maxOf(measure.height(it, t.sp, textW, maxLines = t.maxLines), ringTop + t.ring) })
    }
    val n = chores.size
    val plan = ListTypes.asSequence().map(::planFor).firstOrNull { it.total + 2 * n * RowPadMin.value <= room }
        ?: planFor(ListTypes.last())
    val pad = ((room - plan.total) / (2 * n)).coerceIn(RowPadMin.value, RowPadMax.value).dp
    Column(modifier = GlanceModifier.defaultWeight().fillMaxWidth()) {
        chores.forEach { ChoreRow(it, wide, plan, pad) }
    }
}

/** A ring and the chore; the whole row is the button. Done ones get a soft disc, struck through and greyed. */
@Composable
private fun ChoreRow(ch: Chore, wide: Boolean, plan: ListPlan, pad: Dp) {
    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .padding(vertical = pad)
            .clickable(actionRunCallback<SelectAction>(actionParametersOf(KeyParam to ch.key)))
            .semantics { contentDescription = if (ch.done) "${ch.name}, done" else ch.name },
        verticalAlignment = Alignment.Top,
    ) {
        Box(modifier = GlanceModifier.padding(top = plan.ringTop)) {
            Image(
                provider = ImageProvider(if (ch.done) R.drawable.ic_done else R.drawable.ic_todo),
                contentDescription = null,
                modifier = GlanceModifier.size(plan.type.ring),
            )
        }
        Spacer(GlanceModifier.width(RingGap))
        Text(
            if (wide) ch.name else ch.shortName,
            modifier = GlanceModifier.defaultWeight(),
            style = TextStyle(
                color = if (ch.done) Ember.muted else Ember.ink,
                fontSize = plan.type.sp.sp,
                textDecoration = if (ch.done) TextDecoration.LineThrough else TextDecoration.None,
            ),
            maxLines = plan.type.maxLines,
        )
    }
}

/**
 * A chore was tapped: the whole widget becomes two halves. Left checks it off (or, for one
 * that's already done, takes it back), right backs out with nothing changed.
 */
@Composable
private fun RowScope.CheckOrCancel(ch: Chore) {
    Box(
        modifier = GlanceModifier
            .defaultWeight()
            .fillMaxHeight()
            .clickable(actionRunCallback<ConfirmAction>(actionParametersOf(KeyParam to ch.key, DoneParam to !ch.done)))
            .semantics { contentDescription = if (ch.done) "Not done after all: ${ch.name}" else "Done: ${ch.name}" },
        contentAlignment = Alignment.Center,
    ) {
        if (ch.done) {
            Image(ImageProvider(R.drawable.ic_undo), contentDescription = null, modifier = GlanceModifier.size(38.dp, 30.dp))
        } else {
            Image(ImageProvider(R.drawable.ic_check), contentDescription = null, modifier = GlanceModifier.size(38.dp, 28.dp))
        }
    }
    Line()
    Box(
        modifier = GlanceModifier
            .defaultWeight()
            .fillMaxHeight()
            .clickable(actionRunCallback<CancelAction>())
            .semantics { contentDescription = "Cancel" },
        contentAlignment = Alignment.Center,
    ) {
        Image(ImageProvider(R.drawable.ic_close), contentDescription = null, modifier = GlanceModifier.size(30.dp))
    }
}

/** Everything's checked off: the bear and these words, until the new list. Tap to look back (and undo). */
@Composable
private fun AllDone() {
    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .padding(start = EdgeStart, end = EdgeEnd)
            .clickable(actionRunCallback<PeekAction>())
            .semantics { contentDescription = "Enjoy your day. Show the list" },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Bear()
            Spacer(GlanceModifier.height(6.dp))
            Text(
                "Enjoy your day",
                style = TextStyle(color = Ember.ink, fontSize = 17.sp, fontWeight = FontWeight.Normal, textAlign = TextAlign.Center),
            )
        }
    }
}

/** Hearth's polar bear (drawn on the "Hearth widget" design canvas), for the restful screens. */
@Composable
private fun Bear() {
    Image(ImageProvider(R.drawable.bear), contentDescription = null, modifier = GlanceModifier.size(72.dp))
}

@Composable
private fun Message(title: String, sub: String?, action: Action?, bear: Boolean = false) {
    val words = listOfNotNull(title, sub).joinToString(". ")
    val base = GlanceModifier
        .fillMaxSize()
        .padding(start = EdgeStart, end = EdgeEnd)
        .semantics { contentDescription = words }
    Column(
        modifier = if (action != null) base.clickable(action) else base,
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (bear) {
            Bear()
            Spacer(GlanceModifier.height(6.dp))
        }
        Text(
            title,
            style = TextStyle(
                color = Ember.ink,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            ),
        )
        if (sub != null) {
            Spacer(GlanceModifier.height(2.dp))
            Text(sub, style = TextStyle(color = Ember.muted, fontSize = 12.sp, textAlign = TextAlign.Center))
        }
    }
}

/**
 * Measures text the way the home screen will draw it. A widget can't measure itself, and its
 * text is laid out in the device's own theme (Google Sans on a Pixel, a little taller than the
 * app's Roboto), so this measures with a TextView in that theme. If one can't be made here, it
 * falls back to the plain system font with some room to spare.
 */
private class TextMeasure(context: Context) {
    private val dm = context.resources.displayMetrics
    private val view: TextView? = runCatching {
        TextView(ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault_Light_DarkActionBar))
    }.getOrNull()
    private val font: Typeface? = view?.typeface

    fun height(text: String, sp: Float, width: Dp, bold: Boolean = false, maxLines: Int = 2): Dp {
        val px = (width.value * dm.density).toInt().coerceAtLeast(1)
        val measured = view?.let { v ->
            runCatching {
                v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
                v.setTypeface(font, if (bold) Typeface.BOLD else Typeface.NORMAL)
                v.maxLines = maxLines
                v.ellipsize = TextUtils.TruncateAt.END
                v.text = text
                v.measure(
                    View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                v.measuredHeight.toFloat()
            }.getOrNull()
        } ?: plain(text, sp, px, bold, maxLines)
        return (measured / dm.density).dp
    }

    private fun plain(text: String, sp: Float, px: Int, bold: Boolean, maxLines: Int): Float {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, dm)
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, px)
            .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setUseLineSpacingFromFallbacks(true)
            .setIncludePad(true)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setMaxLines(maxLines)
            .build()
        return layout.height * 1.12f
    }
}

private fun titleText(day: Day?, lookingBack: Boolean): String = dayName(day).let { if (lookingBack) "‹ $it" else it }

/**
 * [text] turned a quarter clockwise so it reads top to bottom, cut to its ink so it centres
 * true. Widgets can't turn text, so it goes up as a picture, drawn in the phone's own font.
 */
private fun sidewaysWord(context: Context, text: String): Bitmap {
    val dm = context.resources.displayMetrics
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, dm)
        letterSpacing = 0.3f
        color = Ember.hearth
    }
    val ink = Rect().also { paint.getTextBounds(text, 0, text.length, it) }
    val margin = 2
    val bmp = Bitmap.createBitmap(ink.height() + 2 * margin, ink.width() + 2 * margin, Bitmap.Config.ARGB_8888)
    Canvas(bmp).apply {
        // turned, the text's x runs down the picture and its y runs right to left
        rotate(90f)
        drawText(text, (margin - ink.left).toFloat(), (-margin - ink.bottom).toFloat(), paint)
    }
    return bmp
}

private fun dayName(day: Day?): String = day?.let {
    runCatching { LocalDate.parse(it.date).dayOfWeek.getDisplayName(DayNameStyle.FULL, Locale.getDefault()) }.getOrNull()
} ?: "Today"

private fun openHearth(baseUrl: String): Action =
    actionStartActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$baseUrl/")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

// ---------------------------------------------------------------- taps

private val KeyParam = ActionParameters.Key<String>("key")
private val DoneParam = ActionParameters.Key<Boolean>("done")

/** Tap a chore: the widget turns into check | cancel. */
class SelectAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Ui.selected.value = parameters[KeyParam]
        Ui.armTimeout(context)
        ChoresWidget().update(context, glanceId)
    }
}

/** Check (or take it back): mark it on the phone now, tell the house in the background. */
class ConfirmAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val key = parameters[KeyParam] ?: return
        val done = parameters[DoneParam] ?: true
        // back to the list, or straight to "Enjoy your day" if that was the last one
        Ui.reset()
        Ui.armTimeout(context)
        Store(context).check(key, done)
        ChoresWidget.redraw(context)
        Sync.refreshSoon(context)
    }
}

class CancelAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Ui.selected.value = null
        Ui.armTimeout(context)
        ChoresWidget().update(context, glanceId)
    }
}

/** Tap "Enjoy your day" to see the finished list again. */
class PeekAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Ui.peek.value = true
        Ui.selected.value = null
        Ui.armTimeout(context)
        ChoresWidget().update(context, glanceId)
    }
}

/** Tap the day's name: back to the normal view, and check with the house. */
class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Ui.reset()
        Ui.armTimeout(context)
        ChoresWidget().update(context, glanceId)
        Sync.refreshSoon(context)
    }
}
