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
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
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
    /** The row that's showing Done / Cancel. */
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

@Composable
private fun isWide() = LocalSize.current.width >= 250.dp

@Composable
private fun WidgetBody(v: WidgetView, selected: String?, peek: Boolean) {
    val c = GlanceTheme.colors
    val day = v.day
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .cornerRadius(22.dp)
            .background(c.widgetBackground)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Header(v)
        Spacer(GlanceModifier.height(2.dp))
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
                day.allDone && !peek -> Message(
                    title = "Done for the day",
                    sub = "New list at 4 AM",
                    action = actionRunCallback<PeekAction>(actionParametersOf(ShowParam to true)),
                    emoji = "🔥",
                )
                else -> ChoreList(day, selected, finished = day.allDone)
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

@Composable
private fun Header(v: WidgetView) {
    val c = GlanceTheme.colors
    val day = v.day
    val title = day?.let {
        runCatching { LocalDate.parse(it.date).dayOfWeek.getDisplayName(DayNameStyle.FULL, Locale.getDefault()) }.getOrNull()
    } ?: "Today"
    Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            modifier = GlanceModifier.defaultWeight().clickable(openHearth(v.baseUrl)),
            style = TextStyle(color = c.onSurface, fontSize = 15.sp, fontWeight = FontWeight.Bold),
            maxLines = 1,
        )
        if (day != null && day.chores.isNotEmpty()) {
            Text(
                "${day.doneCount}/${day.chores.size}",
                style = TextStyle(color = c.onSurfaceVariant, fontSize = 12.sp),
            )
        }
        Box(
            modifier = GlanceModifier.padding(start = 6.dp, top = 4.dp, bottom = 4.dp)
                .clickable(actionRunCallback<RefreshAction>()),
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_refresh),
                contentDescription = "Refresh",
                modifier = GlanceModifier.size(16.dp),
                colorFilter = ColorFilter.tint(c.onSurfaceVariant),
            )
        }
    }
}

@Composable
private fun ChoreList(day: Day, selected: String?, finished: Boolean) {
    val wide = isWide()
    LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
        if (finished) item { FinishedBanner() }
        items(day.chores, itemId = { it.key.hashCode().toLong() }) { chore ->
            if (chore.key == selected) ConfirmRow(chore) else ChoreRow(chore, wide)
        }
    }
}

@Composable
private fun ChoreRow(ch: Chore, wide: Boolean) {
    val c = GlanceTheme.colors
    val strike = if (ch.done) TextDecoration.LineThrough else TextDecoration.None
    val grey = c.outline
    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .padding(vertical = 5.dp)
            .clickable(actionRunCallback<SelectAction>(actionParametersOf(KeyParam to ch.key))),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            provider = ImageProvider(if (ch.done) R.drawable.ic_done else R.drawable.ic_todo),
            contentDescription = if (ch.done) "Done" else "Not done yet",
            modifier = GlanceModifier.size(18.dp),
            colorFilter = ColorFilter.tint(if (ch.done) grey else c.primary),
        )
        Spacer(GlanceModifier.width(8.dp))
        Text(
            if (wide) ch.name else ch.shortName,
            modifier = GlanceModifier.defaultWeight(),
            style = TextStyle(color = if (ch.done) grey else c.onSurface, fontSize = 14.sp, textDecoration = strike),
            maxLines = 2,
        )
        if (wide) {
            Spacer(GlanceModifier.width(8.dp))
            Text(
                "${ch.minutes}m",
                style = TextStyle(color = if (ch.done) grey else c.onSurfaceVariant, fontSize = 12.sp, textDecoration = strike),
            )
        }
    }
}

/** The tapped row: its full name, then the two choices. */
@Composable
private fun ConfirmRow(ch: Chore) {
    val c = GlanceTheme.colors
    Column(modifier = GlanceModifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Column(
            modifier = GlanceModifier
                .fillMaxWidth()
                .cornerRadius(16.dp)
                .background(c.secondaryContainer)
                .padding(8.dp),
        ) {
            Text(
                ch.name,
                style = TextStyle(color = c.onSecondaryContainer, fontSize = 13.sp, fontWeight = FontWeight.Medium),
                maxLines = 3,
            )
            Spacer(GlanceModifier.height(6.dp))
            Row(modifier = GlanceModifier.fillMaxWidth()) {
                Pill(
                    label = if (ch.done) "Not done" else "Done",
                    filled = true,
                    action = actionRunCallback<ConfirmAction>(actionParametersOf(KeyParam to ch.key, DoneParam to !ch.done)),
                    modifier = GlanceModifier.defaultWeight(),
                )
                Spacer(GlanceModifier.width(6.dp))
                Pill(
                    label = "Cancel",
                    filled = false,
                    action = actionRunCallback<CancelAction>(),
                    modifier = GlanceModifier.defaultWeight(),
                )
            }
        }
    }
}

@Composable
private fun Pill(label: String, filled: Boolean, action: Action, modifier: GlanceModifier) {
    val c = GlanceTheme.colors
    Box(
        modifier = modifier
            .cornerRadius(16.dp)
            .background(if (filled) c.primary else c.surface)
            .padding(vertical = 8.dp)
            .clickable(action),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = TextStyle(
                color = if (filled) c.onPrimary else c.onSurface,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
        )
    }
}

/** Shown above a finished list you've opened back up; tap it to go back to "Done for the day". */
@Composable
private fun FinishedBanner() {
    val c = GlanceTheme.colors
    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .padding(vertical = 5.dp)
            .clickable(actionRunCallback<PeekAction>(actionParametersOf(ShowParam to false))),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "🔥 All done",
            modifier = GlanceModifier.defaultWeight(),
            style = TextStyle(color = c.primary, fontSize = 13.sp, fontWeight = FontWeight.Bold),
            maxLines = 1,
        )
        Text("hide", style = TextStyle(color = c.onSurfaceVariant, fontSize = 12.sp))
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
                fontSize = if (emoji != null) 17.sp else 14.sp,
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

private fun openHearth(baseUrl: String): Action =
    actionStartActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$baseUrl/")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

// ---------------------------------------------------------------- taps

private val KeyParam = ActionParameters.Key<String>("key")
private val DoneParam = ActionParameters.Key<Boolean>("done")
private val ShowParam = ActionParameters.Key<Boolean>("show")

/** Tap a chore: it opens up to show Done / Cancel. */
class SelectAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Ui.selected.value = parameters[KeyParam]
        ChoresWidget().update(context, glanceId)
    }
}

/** Done (or Not done): mark it on the phone now, tell the house in the background. */
class ConfirmAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val key = parameters[KeyParam] ?: return
        val done = parameters[DoneParam] ?: true
        Ui.selected.value = null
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

class PeekAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Ui.peek.value = parameters[ShowParam] ?: true
        Ui.selected.value = null
        ChoresWidget().update(context, glanceId)
    }
}

class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Sync.refreshSoon(context)
    }
}
