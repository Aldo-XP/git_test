package com.aldo.hearth

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** One-time setup: whose phone is this. Everything else happens on the home screen widget. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Sync.ensureScheduled(this)
        setContent { HearthTheme { SetupScreen() } }
    }
}

@Composable
private fun HearthTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(ctx)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
private fun SetupScreen() {
    val ctx = LocalContext.current
    val store = remember { Store(ctx) }
    val scope = rememberCoroutineScope()

    var people by remember { mutableStateOf<List<Person>>(emptyList()) }
    var me by remember { mutableStateOf(store.person) }
    var status by remember { mutableStateOf<String?>(null) }
    var summary by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showConnection by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf(store.baseUrl) }
    var invite by remember { mutableStateOf("") }

    /** Ask the house for the list (whoever's it is, or Esteban's just to learn the names). */
    suspend fun connect() {
        busy = true
        status = null
        try {
            val who = store.person ?: "p1"
            val json = withContext(Dispatchers.IO) { Net.today(store, who) }
            people = parsePeople(json)
            if (store.person != null) {
                store.saveDay(json)
                store.lastError = null
                store.day()?.let { d ->
                    summary = if (d.chores.isEmpty()) "Nothing on your list today."
                    else "Today: ${d.chores.size} chores, ${d.minutes} min (${d.doneCount} done)."
                }
                ChoresWidget.redraw(ctx)
            }
            status = "Connected to the house."
        } catch (e: IOException) {
            status = Sync.describe(e)
            showConnection = true
        } finally {
            busy = false
        }
    }

    LaunchedEffect(Unit) { connect() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("🔥 Hearth", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
        Text(
            "Today's chores on your home screen. Tap one, then Done. The list turns over at 4 AM.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Whose phone is this?", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                if (people.isEmpty()) {
                    Text(if (busy) "Asking the house…" else "Can't see the house yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    for (p in people) {
                        val pick: () -> Unit = {
                            store.person = p.id
                            me = p.id
                            summary = null
                            scope.launch { connect() }
                            Sync.refreshSoon(ctx)
                        }
                        if (me == p.id) {
                            Button(onClick = pick, modifier = Modifier.weight(1f)) { Text(p.name.ifBlank { p.id }) }
                        } else {
                            OutlinedButton(onClick = pick, modifier = Modifier.weight(1f)) { Text(p.name.ifBlank { p.id }) }
                        }
                    }
                }
                summary?.let { Text(it) }
                status?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp) }
            }
        }

        if (me != null) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Put it on your home screen", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                    val awm = AppWidgetManager.getInstance(ctx)
                    if (awm.isRequestPinAppWidgetSupported) {
                        Button(onClick = { pinWidget(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Add the widget") }
                    }
                    Text(
                        "Or long-press an empty spot on your home screen → Widgets → Hearth.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                    )
                }
            }
        }

        OutlinedButton(
            onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(store.baseUrl + "/"))) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Open the full Hearth app") }

        TextButton(onClick = { showConnection = !showConnection }) {
            Text(if (showConnection) "Hide connection settings" else "Connection settings")
        }
        if (showConnection) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = address,
                        onValueChange = { address = it },
                        label = { Text("House address") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = invite,
                        onValueChange = { invite = it },
                        label = { Text("Invite link or key (only to change it)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        enabled = !busy,
                        onClick = {
                            applyConnection(store, address, invite)
                            address = store.baseUrl
                            invite = ""
                            scope.launch { connect() }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Save and test") }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** Accepts a bare key or the whole invite link (https://host:8443/?key=…), which also sets the address. */
private fun applyConnection(store: Store, address: String, invite: String) {
    val text = invite.trim()
    if (text.contains("key=")) {
        val uri = Uri.parse(text)
        uri.getQueryParameter("key")?.let { store.key = it }
        if (uri.scheme != null && uri.authority != null) store.baseUrl = "${uri.scheme}://${uri.authority}"
        else if (address.isNotBlank()) store.baseUrl = address
    } else {
        if (text.isNotEmpty()) store.key = text
        if (address.isNotBlank()) store.baseUrl = address
    }
}

private fun pinWidget(context: Context) {
    val awm = AppWidgetManager.getInstance(context)
    awm.requestPinAppWidget(ComponentName(context, ChoresWidgetReceiver::class.java), null, null)
}
