package io.github.lingshf.pianocoach.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import pianocoach.practice.HistoryEntry
import pianocoach.score.HandSelection
import pianocoach.score.ScaleKey
import pianocoach.score.Scales

/** A key's progress in the Scales grid (ux.md "Scales"). */
enum class ScaleMark(
    val text: String,
) {
    NONE("not practised"),
    PRACTISED("practised"),
    COMPLETED("ladder completed"),
}

/** The Scales grid's marks and Home's last scale, from the profile's history. */
object ScaleProgress {
    /**
     * Each key's mark for [octaves]: a ring once practised, a filled dot once a tempo ladder on it was completed on
     * the whole scale with both hands together at a target of 100 % or more.
     */
    fun marks(
        history: List<HistoryEntry>,
        octaves: Int,
    ): Map<ScaleKey, ScaleMark> {
        val byId = history.groupBy { it.scoreId }
        return Scales.ALL.associateWith { key ->
            val entries = byId[Scales.id(key, octaves)].orEmpty()
            when {
                entries.any(::completesScale) -> ScaleMark.COMPLETED
                entries.isNotEmpty() -> ScaleMark.PRACTISED
                else -> ScaleMark.NONE
            }
        }
    }

    private fun completesScale(e: HistoryEntry): Boolean {
        val ladder = e.ladder ?: return false
        return ladder.complete && e.hands == HandSelection.BOTH && e.section == null && ladder.target >= 100
    }

    /** "D major · reached 68 %": the scale practised last, or null when none was. */
    fun lastLine(history: List<HistoryEntry>): String? {
        val e = history.filter { Scales.isScale(it.scoreId) }.maxByOrNull { it.finishedAtMs } ?: return null
        val (key, octaves) = Scales.parseId(e.scoreId) ?: return null
        val result =
            e.ladder?.let { l -> l.reached?.let { "reached $it %" } ?: "first step not reached yet" }
                ?: e.tempoPercent?.let { "$it %" }
                ?: "wait mode"
        return listOfNotNull(key.name, "2 octaves".takeIf { octaves == 2 }, result).joinToString(" · ")
    }
}

/** Home's Scales card: the last scale practised and Choose a scale. */
@Composable
fun ScalesCard(
    last: String?,
    onChoose: () -> Unit,
) {
    Card(Modifier.fillMaxWidth().testTag("scalesCard")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Scales", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                last ?: "Major and harmonic minor scales in every key, through the tempo ladder.",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("scalesLast"),
            )
            OutlinedButton(onClick = onChoose, modifier = Modifier.testTag("chooseScale")) { Text("Choose a scale") }
        }
    }
}

/** The Scales screen (ux.md "Scales"): the Octaves choice and the 24 keys with their progress. */
@Composable
fun ScalesScreen(
    history: List<HistoryEntry>,
    octaves: Int,
    onOctaves: (Int) -> Unit,
    onOpen: (ScaleKey) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val marks = remember(history, octaves) { ScaleProgress.marks(history, octaves) }
    Column(modifier.testTag("scalesScreen")) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("scales-back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text("Scales", style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("screenTitle"))
        }
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Octaves", style = MaterialTheme.typography.titleSmall)
                for (n in 1..2) {
                    FilterChip(
                        selected = octaves == n,
                        onClick = { onOctaves(n) },
                        label = { Text("$n") },
                        modifier = Modifier.testTag("octaves-$n"),
                    )
                }
            }
            // The columns keep their 48 dp; where the 12 do not fit, the grid scrolls sideways.
            Column(
                Modifier.horizontalScroll(rememberScrollState()).testTag("scalesGrid"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (row in listOf(Scales.MAJORS, Scales.MINORS)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { key -> ScaleKeyButton(key, marks[key] ?: ScaleMark.NONE) { onOpen(key) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScaleKeyButton(
    key: ScaleKey,
    mark: ScaleMark,
    onClick: () -> Unit,
) {
    val color = MaterialTheme.colorScheme.primary
    Column(
        Modifier
            .size(48.dp)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "${key.name}, ${mark.text}" }
            .testTag("scaleKey:${key.slug}"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(key.label, style = MaterialTheme.typography.titleSmall)
        Box(Modifier.padding(top = 2.dp).size(8.dp)) {
            when (mark) {
                ScaleMark.NONE -> {}
                ScaleMark.PRACTISED -> Box(Modifier.size(8.dp).border(1.5.dp, color, CircleShape))
                ScaleMark.COMPLETED -> Box(Modifier.size(8.dp).background(color, CircleShape))
            }
        }
    }
}
