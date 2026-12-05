package com.aldo.hearth

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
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
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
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
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.LocalDate
import java.util.Locale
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
            GlanceTheme { WidgetBody(view, selected, peek) }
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

// ---------------------------------------------------------------- layout
//
//  the list                               a chore tapped
//  +-----------------------+---+          +-----------+-----------+
//  | Saturday              | H |          |           |           |
//  | ( ) Kitchen reset     | E |          |     ✓     |     ✗     |
//  | ( ) Laundry           | A |          |           |           |
//  | (✓) Sweep porch       | R |          +-----------+-----------+
//  |                       | T |
//  |                       | H |
//  +-----------------------+---+

@Composable
private fun isWide() = LocalSize.current.width >= 250.dp

@Composable
private fun WidgetBody(v: WidgetView, selected: String?, peek: Boolean) {
    val c = GlanceTheme.colors
    val picked = v.day?.chores?.firstOrNull { it.key == selected }
    // A square, as drawn: home-screen cells usually run a little taller than wide, so the card
    // is never taller than it is wide and sits centred in its cells. Stretched wide, it fills.
    val size = LocalSize.current
    val card = if (size.height > size.width) GlanceModifier.size(size.width, size.width) else GlanceModifier.fillMaxSize()
    Box(modifier = GlanceModifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Row(
            modifier = card
                .appWidgetBackground()
                .cornerRadius(22.dp)
                .background(c.widgetBackground),
        ) {
            if (picked != null) {
                CheckOrCancel(picked)
            } else {
                ListSide(v, peek)
                Line()
                HearthStrip(v.baseUrl)
            }
        }
    }
}

/** The full-height line between the two sides. */
@Composable
private fun Line() {
    Box(modifier = GlanceModifier.width(1.5.dp).fillMaxHeight().background(GlanceTheme.colors.outline)) {}
}

/** The day's name, then the chores (or a word about them). Tap the day's name to refresh. */
@Composable
private fun RowScope.ListSide(v: WidgetView, peek: Boolean) {
    val c = GlanceTheme.colors
    val day = v.day
    Column(
        modifier = GlanceModifier
            .defaultWeight()
            .fillMaxHeight()
            .padding(start = 14.dp, top = 12.dp, end = 10.dp, bottom = 8.dp),
    ) {
        Text(
            dayName(day),
            modifier = GlanceModifier.fillMaxWidth().clickable(actionRunCallback<RefreshAction>()),
            style = TextStyle(color = c.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Bold),
            maxLines = 1,
        )
        Spacer(GlanceModifier.height(6.dp))
        Box(modifier = GlanceModifier.defaultWeight().fillMaxWidth()) {
            when {
                !v.ready -> Message(
                    title = "Set up Hearth",
                    sub = "Tap to pick whose phone this is",
                    action = actionStartActivity<MainActivity>(),
                )
                day == null -> Message(
                    title = v.error ?: "Getting today's chores…",
                    sub = "Tap to try again",
                    action = actionRunCallback<RefreshAction>(),
                )
                day.chores.isEmpty() -> Message(
                    title = "Nothing today",
                    sub = "Go enjoy the house",
                    action = null,
                    emoji = "☕",
                )
                // everything checked off: just this, until the new list. Tap it to look back (and undo).
                day.allDone && !peek -> Message(
                    title = "You've done your part",
                    sub = null,
                    action = actionRunCallback<PeekAction>(),
                )
                else -> ChoreList(day)
            }
        }
        if (day != null && v.error != null) {
            Text(
                v.error,
                style = TextStyle(color = c.onSurfaceVariant, fontSize = 10.sp),
                maxLines = 1,
            )
        }
    }
}

/** H-E-A-R-T-H down the right edge. Tap it for the full app. */
@Composable
private fun HearthStrip(baseUrl: String) {
    val c = GlanceTheme.colors
    Column(
        modifier = GlanceModifier
            .width(30.dp)
            .fillMaxHeight()
            .padding(vertical = 10.dp)
            .clickable(openHearth(baseUrl))
            .semantics { contentDescription = "Open Hearth" },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        "HEARTH".forEach { letter ->
            Box(modifier = GlanceModifier.defaultWeight().fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    letter.toString(),
                    style = TextStyle(
                        color = c.primary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    ),
                )
            }
        }
    }
}

@Composable
private fun ChoreList(day: Day) {
    val wide = isWide()
    LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
        items(day.chores, itemId = { it.key.hashCode().toLong() }) { chore -> ChoreRow(chore, wide) }
    }
}

/** A big circle and the chore. Done ones are filled in, struck through and greyed out. */
@Composable
private fun ChoreRow(ch: Chore, wide: Boolean) {
    val c = GlanceTheme.colors
    val grey = c.outline
    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clickable(actionRunCallback<SelectAction>(actionParametersOf(KeyParam to ch.key))),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            provider = ImageProvider(if (ch.done) R.drawable.ic_done else R.drawable.ic_todo),
            contentDescription = if (ch.done) "Done" else "Not done yet",
            modifier = GlanceModifier.size(22.dp),
            colorFilter = ColorFilter.tint(if (ch.done) grey else c.primary),
        )
        Spacer(GlanceModifier.width(8.dp))
        Text(
            if (wide) ch.name else ch.shortName,
            modifier = GlanceModifier.defaultWeight(),
            style = TextStyle(
                color = if (ch.done) grey else c.onSurface,
                fontSize = 14.sp,
                textDecoration = if (ch.done) TextDecoration.LineThrough else TextDecoration.None,
            ),
            maxLines = 2,
        )
    }
}

/**
 * A chore was tapped: the whole widget becomes two halves. Left checks it off (or, for one
 * that's already done, takes it back), right backs out with nothing changed.
 */
@Composable
private fun RowScope.CheckOrCancel(ch: Chore) {
    val c = GlanceTheme.colors
    Box(
        modifier = GlanceModifier
            .defaultWeight()
            .fillMaxHeight()
            .clickable(actionRunCallback<ConfirmAction>(actionParametersOf(KeyParam to ch.key, DoneParam to !ch.done))),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider = ImageProvider(if (ch.done) R.drawable.ic_undo else R.drawable.ic_check),
            contentDescription = if (ch.done) "Not done after all: ${ch.name}" else "Done: ${ch.name}",
            modifier = GlanceModifier.size(56.dp),
            colorFilter = ColorFilter.tint(c.primary),
        )
    }
    Line()
    Box(
        modifier = GlanceModifier
            .defaultWeight()
            .fillMaxHeight()
            .clickable(actionRunCallback<CancelAction>()),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider = ImageProvider(R.drawable.ic_close),
            contentDescription = "Cancel",
            modifier = GlanceModifier.size(56.dp),
            colorFilter = ColorFilter.tint(c.onSurfaceVariant),
        )
    }
}

@Composable
private fun Message(title: String, sub: String?, action: Action?, emoji: String? = null) {
    val c = GlanceTheme.colors
    val base = GlanceModifier.fillMaxSize()
    Column(
        modifier = if (action != null) base.clickable(action) else base,
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (emoji != null) Text(emoji, style = TextStyle(fontSize = 24.sp))
        Text(
            title,
            style = TextStyle(
                color = c.onSurface,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            ),
        )
        if (sub != null) {
            Spacer(GlanceModifier.height(2.dp))
            Text(sub, style = TextStyle(color = c.onSurfaceVariant, fontSize = 12.sp, textAlign = TextAlign.Center))
        }
    }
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
        ChoresWidget().update(context, glanceId)
    }
}

/** Check (or take it back): mark it on the phone now, tell the house in the background. */
class ConfirmAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val key = parameters[KeyParam] ?: return
        val done = parameters[DoneParam] ?: true
        // back to the list, or straight to "You've done your part" if that was the last one
        Ui.reset()
        Store(context).check(key, done)
        ChoresWidget.redraw(context)
        Sync.refreshSoon(context)
    }
}

class CancelAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Ui.selected.value = null
        ChoresWidget().update(context, glanceId)
    }
}

/** Tap "You've done your part" to see the finished list again. */
class PeekAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Ui.peek.value = true
        Ui.selected.value = null
        ChoresWidget().update(context, glanceId)
    }
}

/** Tap the day's name: back to the normal view, and check with the house. */
class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Ui.reset()
        ChoresWidget().update(context, glanceId)
        Sync.refreshSoon(context)
    }
}
