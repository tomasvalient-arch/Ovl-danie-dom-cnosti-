@file:OptIn(ExperimentalMaterial3Api::class)

package sk.domov.ovladanie

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Otvorí sa pri pridávaní widgetu na plochu: používateľ vyberie zariadenie, ktoré widget ovláda. */
class WidgetConfigActivity : ComponentActivity() {
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Ak používateľ odíde späť bez výberu, widget sa nepridá.
        setResult(Activity.RESULT_CANCELED)
        widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        // len widget tejto appky (DomovWidgetProvider) – aktivitu môže spustiť aj iná appka s ľubovoľným id
        val provider = runCatching { AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId)?.provider }.getOrNull()
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID ||
            provider?.packageName != packageName || provider.className != DomovWidgetProvider::class.java.name
        ) {
            finish()
            return
        }
        val devices = DeviceStore(this).load()
        // viacnásobný vypínač: jeden riadok na každý okruh (widget prepína len ten okruh)
        val choices = devices.flatMap { d ->
            val channels = runCatching { widgetChannels(d, StateCache.load(this, d.id) ?: emptyMap()) }.getOrDefault(emptyList())
            if (channels.isEmpty()) listOf(WidgetChoice(d, null, null)) else channels.map { (dp, label) -> WidgetChoice(d, dp, label) }
        }
        setContent {
            HomeTheme { WidgetPicker(choices) { pick(it) } }
        }
    }

    private fun pick(choice: WidgetChoice) {
        val device = choice.device
        val appContext = applicationContext
        val id = widgetId
        WidgetPrefs.set(appContext, id, device.id)
        WidgetPrefs.setChannel(appContext, id, choice.dp, choice.label)
        DomovWidgetProvider.render(appContext, id)
        Thread { DomovWidgetProvider.refresh(appContext, id) }.start()
        setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        finish()
    }
}

/** Riadok výberu widgetu: zariadenie, prípadne jeden jeho okruh. */
private data class WidgetChoice(val device: Device, val dp: String?, val label: String?) {
    val key: String get() = device.id + "|" + (dp ?: "")
}

@Composable
private fun WidgetPicker(devices: List<WidgetChoice>, onPick: (WidgetChoice) -> Unit) {
    Scaffold(topBar = { TopAppBar(title = { Text("Vyber zariadenie pre widget") }) }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    text = "Ťuknutím na widget na ploche sa zariadenie zapne alebo vypne. " +
                        "Pri spotrebičoch (napr. fritéza) dávaj pozor, čo sa po zapnutí spustí.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (devices.isEmpty()) {
                item {
                    Text("Najprv pridaj zariadenie v appke Domov.", modifier = Modifier.padding(vertical = 16.dp))
                }
            }
            items(devices, key = { it.key }) { choice ->
                val device = choice.device
                Card(onClick = { onPick(choice) }, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(device.name + (choice.label?.let { " · $it" } ?: ""), style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (device.isSub) "Zigbee (cez bránu)" else device.ip,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
