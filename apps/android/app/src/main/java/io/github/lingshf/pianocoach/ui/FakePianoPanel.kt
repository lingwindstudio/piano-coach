package io.github.lingshf.pianocoach.ui

import android.content.res.AssetManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.lingshf.pianocoach.input.FakePiano
import io.github.lingshf.pianocoach.input.FakePianoScripts
import io.github.lingshf.pianocoach.input.FakeStep
import io.github.lingshf.pianocoach.input.OutMessage

/**
 * The note input of the shared practice fixtures bundled into debug builds (assets/fakepiano/practice).
 * Tempo fixtures are not offered: tempo mode (R6) is not implemented yet.
 */
fun fakePianoFixtures(assets: AssetManager): List<Pair<String, List<FakeStep>>> =
    listOf("practice").flatMap { dir ->
        (runCatching { assets.list("fakepiano/$dir") }.getOrNull() ?: emptyArray())
            .filter { it.endsWith(".json") }
            .sorted()
            .map { name ->
                "$dir/${name.removeSuffix(".json")}" to
                    FakePianoScripts.parseFixture(assets.open("fakepiano/$dir/$name").bufferedReader().use { it.readText() })
            }
    }

/**
 * Debug panel for the simulated piano: plays the current notes (with or without a wrong note) or
 * the MIDI input of a shared fixture against the current score (its expected notes, section and
 * goal are not loaded, so results are not the fixture's), unplugs and plugs it in, and shows how
 * many notes the app sent to it. A running performance ends with its connection, and goes on when the screen is
 * recreated (it runs in [AppCore.playOnFakePiano]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FakePianoPanel(piano: FakePiano, core: AppCore, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val fixtures = remember(context) { fakePianoFixtures(context.assets) }
    val connected by piano.connected.collectAsState()
    val plugged by piano.plugged.collectAsState()
    val received by piano.received.collectAsState()
    var menu by remember { mutableStateOf(false) }

    fun play(steps: List<FakeStep>) = core.playOnFakePiano(piano, steps)

    Card(modifier.testTag("fakePiano")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${piano.name}: simulated keyboard", style = MaterialTheme.typography.titleSmall)
            Text(
                when {
                    !plugged -> "Unplugged"
                    connected -> "Connected. Notes received from the app: ${received.count { it.type == OutMessage.Type.ON }}"
                    else -> "Plugged in. Pick it under Input to use it."
                },
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("fakePianoStatus"),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = { play(FakePianoScripts.perform(core.sectionEvents())) },
                    enabled = connected,
                    modifier = Modifier.testTag("fakePianoPlay"),
                ) { Text("Play notes") }
                OutlinedButton(
                    onClick = { play(FakePianoScripts.perform(core.sectionEvents(), wrongBefore = setOf(1))) },
                    enabled = connected,
                ) { Text("Play with a mistake") }
                Box {
                    OutlinedButton(
                        onClick = { menu = true },
                        enabled = connected && fixtures.isNotEmpty(),
                        modifier = Modifier.testTag("fakePianoFixtures"),
                    ) { Text("Fixture MIDI…") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        fixtures.forEach { (name, steps) ->
                            DropdownMenuItem(text = { Text(name) }, modifier = Modifier.testTag("fixture:$name"), onClick = {
                                menu = false
                                play(steps)
                            })
                        }
                    }
                }
                TextButton(onClick = core::stopFakePiano) { Text("Stop") }
                TextButton(onClick = { if (plugged) piano.unplug() else piano.plugIn() }, modifier = Modifier.testTag("fakePianoPlug")) {
                    Text(if (plugged) "Unplug" else "Plug in")
                }
                TextButton(onClick = piano::clearReceived) { Text("Clear received") }
            }
        }
    }
}
