package io.github.lingshf.pianocoach.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.lingshf.pianocoach.input.ConnectionState
import io.github.lingshf.pianocoach.practice.HistoryRead
import io.github.lingshf.pianocoach.score.LibraryAssets
import io.github.lingshf.pianocoach.score.ScoreInfo
import pianocoach.drill.DrillBank
import pianocoach.drill.DrillLevels
import pianocoach.drill.DrillRecord
import pianocoach.drill.EarRecord
import pianocoach.drill.IntervalAccuracy
import pianocoach.drill.IntervalRecord
import pianocoach.drill.KeyLevels
import pianocoach.practice.HistoryEntry
import pianocoach.practice.PracticeDays
import pianocoach.profile.Profile
import pianocoach.profile.Profiles
import pianocoach.score.FingeringDisplay
import pianocoach.score.Scales
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Phones are narrower than this: bottom navigation; wider windows get a navigation rail (docs/ux.md). */
val RailWidth = 600.dp

private val LightColors =
    lightColorScheme(
        primary = Color(0xFF3B5B78),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFD5E4F3),
        onPrimaryContainer = Color(0xFF0D1F2E),
        secondary = Color(0xFF56616C),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFDCE3EA),
        onSecondaryContainer = Color(0xFF131C24),
        background = Color(0xFFF8F9FB),
        surface = Color(0xFFF8F9FB),
        surfaceVariant = Color(0xFFE0E4E9),
        onSurfaceVariant = Color(0xFF42484F),
        outline = Color(0xFF737980),
        outlineVariant = Color(0xFFC2C7CE),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF2F4F7),
        surfaceContainer = Color(0xFFECEFF3),
        surfaceContainerHigh = Color(0xFFE6E9EE),
        surfaceContainerHighest = Color(0xFFE0E4E9),
    )

private val DarkColors =
    darkColorScheme(
        primary = Color(0xFFA8C8E6),
        onPrimary = Color(0xFF0D2A41),
        primaryContainer = Color(0xFF244259),
        onPrimaryContainer = Color(0xFFD5E4F3),
        secondary = Color(0xFFBEC7D1),
        onSecondary = Color(0xFF28313A),
        secondaryContainer = Color(0xFF3E4852),
        onSecondaryContainer = Color(0xFFDCE3EA),
        background = Color(0xFF121417),
        surface = Color(0xFF121417),
        surfaceVariant = Color(0xFF42484F),
        onSurfaceVariant = Color(0xFFC2C7CE),
        outline = Color(0xFF8C9199),
        outlineVariant = Color(0xFF42484F),
        surfaceContainerLowest = Color(0xFF0C0E11),
        surfaceContainerLow = Color(0xFF1A1C1F),
        surfaceContainer = Color(0xFF1E2023),
        surfaceContainerHigh = Color(0xFF282A2E),
        surfaceContainerHighest = Color(0xFF333539),
    )

/** The calm Material 3 theme; light or dark as the system is set. */
@Composable
fun PianoCoachTheme(
    dark: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) = MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, content = content)

private val AvatarColours =
    listOf(
        Color(0xFF4F6D8A),
        Color(0xFF5F7F62),
        Color(0xFF8A6A4C),
        Color(0xFF6E5E86),
        Color(0xFF4D7C7A),
        Color(0xFF85595A),
        Color(0xFF6C7445),
        Color(0xFF5B6478),
    )

/** A profile's colour: the stored picture key picks it, so old profiles keep theirs. */
fun avatarColour(picture: String): Color {
    val i = Profiles.PICTURES.keys.indexOf(picture)
    return AvatarColours[(if (i >= 0) i else picture.hashCode().mod(AvatarColours.size)) % AvatarColours.size]
}

/** One or two letters for [nickname]: the first of up to two words. */
fun initials(nickname: String): String =
    nickname
        .trim()
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
        .take(2)
        .joinToString("") { String(Character.toChars(it.codePointAt(0))).uppercase() }
        .ifEmpty { "?" }

/** A profile's initials on its colour; no pictures of people or animals (docs/ux.md). */
@Composable
fun Avatar(
    nickname: String,
    picture: String,
    size: Dp = 32.dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier.size(size).clip(CircleShape).background(avatarColour(picture)),
        contentAlignment = Alignment.Center,
    ) {
        Text(initials(nickname), color = Color.White, fontSize = (size.value * 0.4f).sp, maxLines = 1)
    }
}

@Composable
fun Avatar(
    profile: Profile,
    size: Dp = 32.dp,
    modifier: Modifier = Modifier,
) = Avatar(profile.nickname, profile.picture, size, modifier)

/** What the piano status pill says and its dot's colour. */
fun pianoStatus(state: ConnectionState): Pair<String, Color> =
    when (state) {
        ConnectionState.None -> "No piano" to Color(0xFF8C9199)
        is ConnectionState.Connecting -> "Connecting…" to Color(0xFFC99A2E)
        is ConnectionState.Connected -> state.name to Color(0xFF3E8E5A)
        is ConnectionState.Lost -> "Disconnected" to Color(0xFFB3423A)
        is ConnectionState.Failed -> "Not connected" to Color(0xFFB3423A)
    }

/**
 * The piano status pill; tapping it opens a popover to reconnect, disconnect or go to the piano
 * settings (docs/ux.md "Every screen").
 */
@Composable
fun PianoPill(
    state: ConnectionState,
    onReconnect: (() -> Unit)?,
    onDisconnect: () -> Unit,
    onSettings: () -> Unit,
    compact: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    val (label, dot) = pianoStatus(state)
    Box {
        AssistChip(
            onClick = { open = true },
            label = {
                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = if (compact) 96.dp else 160.dp))
            },
            leadingIcon = { Box(Modifier.size(10.dp).clip(CircleShape).background(dot)) },
            modifier = Modifier.semantics { contentDescription = "Piano: $label" }.testTag("pianoStatus"),
        )
        DropdownMenu(open, onDismissRequest = { open = false }, modifier = Modifier.testTag("pianoMenu")) {
            Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            if (onReconnect != null) {
                DropdownMenuItem(text = { Text("Reconnect") }, onClick = {
                    open = false
                    onReconnect()
                }, modifier = Modifier.testTag("pianoReconnect"))
            }
            if (state is ConnectionState.Connected || state is ConnectionState.Connecting) {
                DropdownMenuItem(text = { Text("Disconnect") }, onClick = {
                    open = false
                    onDisconnect()
                }, modifier = Modifier.testTag("pianoDisconnect"))
            }
            DropdownMenuItem(text = { Text("Piano settings") }, onClick = {
                open = false
                onSettings()
            }, modifier = Modifier.testTag("pianoSettings"))
        }
    }
}

/** The top-right of every screen: piano status, the profile (tap to switch) and Settings. */
@Composable
fun TopActions(
    profile: Profile,
    piano: @Composable () -> Unit,
    onSwitchProfile: () -> Unit,
    onSettings: (() -> Unit)?,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        piano()
        IconButton(
            onClick = onSwitchProfile,
            modifier = Modifier.semantics { contentDescription = "${profile.nickname}, switch profile" }.testTag("switchProfile"),
        ) { Avatar(profile, 32.dp, Modifier.testTag("activeProfile")) }
        if (onSettings != null) {
            IconButton(onClick = onSettings, modifier = Modifier.testTag("openSettings")) {
                Icon(Icons.Filled.Settings, contentDescription = "Settings")
            }
        }
    }
}

/** A top-level screen's header: its title, then [actions]. */
@Composable
fun ScreenHeader(
    title: String,
    actions: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).testTag("screenTitle"))
        actions()
    }
}

private data class Destination(
    val screen: Screen,
    val label: String,
    val icon: ImageVector,
)

private val Destinations =
    listOf(
        Destination(Screen.HOME, "Home", Icons.Filled.Home),
        Destination(Screen.LIBRARY, "Library", Icons.AutoMirrored.Filled.List),
        Destination(Screen.HISTORY, "History", Icons.Filled.DateRange),
    )

private val SettingsDestination = Destination(Screen.SETTINGS, "Settings", Icons.Filled.Settings)

/** Top-level navigation: a bottom bar on phones, a rail with Settings at its foot on wider windows. */
@Composable
fun NavigationShell(
    current: Screen,
    rail: Boolean,
    onNavigate: (Screen) -> Unit,
    content: @Composable (Modifier) -> Unit,
) {
    if (rail) {
        Row(Modifier.fillMaxSize()) {
            NavigationRail(Modifier.testTag("navRail")) {
                Spacer(Modifier.size(8.dp))
                Destinations.forEach { d ->
                    NavigationRailItem(
                        selected = current == d.screen,
                        onClick = { onNavigate(d.screen) },
                        icon = { Icon(d.icon, contentDescription = null) },
                        label = { Text(d.label) },
                        modifier = Modifier.testTag("nav-${d.screen.name.lowercase()}"),
                    )
                }
                Spacer(Modifier.weight(1f))
                NavigationRailItem(
                    selected = current == Screen.SETTINGS,
                    onClick = { onNavigate(Screen.SETTINGS) },
                    icon = { Icon(SettingsDestination.icon, contentDescription = null) },
                    label = { Text(SettingsDestination.label) },
                    modifier = Modifier.testTag("nav-settings"),
                )
            }
            content(Modifier.weight(1f).fillMaxSize())
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            content(Modifier.weight(1f).fillMaxWidth())
            NavigationBar(Modifier.testTag("navBar")) {
                (Destinations + SettingsDestination).forEach { d ->
                    NavigationBarItem(
                        selected = current == d.screen,
                        onClick = { onNavigate(d.screen) },
                        icon = { Icon(d.icon, contentDescription = null) },
                        label = { Text(d.label) },
                        modifier = Modifier.testTag("nav-${d.screen.name.lowercase()}"),
                    )
                }
            }
        }
    }
}

/** The piece to continue: the last one practised, else the one open now. */
fun continuePiece(
    scores: List<ScoreInfo>,
    history: List<HistoryEntry>,
    selected: ScoreInfo?,
): ScoreInfo? {
    val byId = scores.associateBy { AppCore.historyId(it) }
    // Only library pieces: a scale practised last is not Continue (ux.md "Scales").
    return history.filter { it.scoreId in byId }.maxByOrNull { it.finishedAtMs }?.let { byId[it.scoreId] }
        ?: selected?.takeUnless { Scales.isScale(it.asset) }
}

/** Pieces practised most recently first, each once. */
fun recentPieces(
    scores: List<ScoreInfo>,
    history: List<HistoryEntry>,
    limit: Int = 5,
): List<ScoreInfo> {
    val byId = scores.associateBy { AppCore.historyId(it) }
    return history
        .sortedByDescending { it.finishedAtMs }
        .map { it.scoreId }
        .distinct()
        .mapNotNull { byId[it] }
        .take(limit)
}

/** Home: continue the last piece, today against the daily goal and recent pieces (docs/ux.md "Home"). */
@Composable
fun HomeScreen(
    scores: List<ScoreInfo>,
    history: List<HistoryEntry>,
    selected: ScoreInfo?,
    onPractise: (ScoreInfo) -> Unit,
    onLibrary: () -> Unit,
    modifier: Modifier = Modifier,
    onOpen: (ScoreInfo) -> Unit = onPractise,
    zone: ZoneId = ZoneId.systemDefault(),
    today: LocalDate = LocalDate.now(zone),
    lastDrill: DrillRecord? = null,
    onStartDrill: (() -> Unit)? = null,
    lastKeys: DrillRecord? = null,
    onStartKeys: (() -> Unit)? = null,
    drillRead: HistoryRead = HistoryRead.READY,
    onRetryDrill: () -> Unit = {},
    keysRead: HistoryRead = HistoryRead.READY,
    onRetryKeys: () -> Unit = {},
    lastEar: EarRecord? = null,
    onStartEar: (() -> Unit)? = null,
    earRead: HistoryRead = HistoryRead.READY,
    onRetryEar: () -> Unit = {},
    lastInterval: IntervalRecord? = null,
    onStartIntervals: (() -> Unit)? = null,
    intervalRead: HistoryRead = HistoryRead.READY,
    onRetryIntervals: () -> Unit = {},
    onScales: (() -> Unit)? = null,
) {
    val next = continuePiece(scores, history, selected)
    val recent = remember(scores, history) { recentPieces(scores, history) }
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("home"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Continue", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (next == null) {
                    Text("Pick a piece in the library to start.")
                    OutlinedButton(onClick = onLibrary) { Text("Open the library") }
                } else {
                    Text(next.piece?.title?.inLanguage(LibraryAssets.chinese) ?: next.title, style = MaterialTheme.typography.headlineSmall)
                    next.piece
                        ?.composer
                        ?.shown(LibraryAssets.chinese)
                        ?.takeIf { it.isNotBlank() }
                        ?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    Button(onClick = { onPractise(next) }, modifier = Modifier.testTag("continue")) { Text("Continue practising") }
                }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val minutes = PracticeDays.practisedMs(history, today, zone) / 60_000
                val goal = Profiles.DAILY_GOAL_MINUTES
                Text("Daily goal", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Today $minutes/$goal min", style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("dailyGoal"))
                LinearProgressIndicator(progress = { (minutes.toFloat() / goal).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                val week = PracticeDays.week(history, today, zone)
                Row(
                    Modifier
                        .semantics { contentDescription = "${week.count { it }} practice days this week" }
                        .testTag("weekDays"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    week.forEach { practised ->
                        Box(
                            Modifier
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(if (practised) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                        )
                    }
                }
            }
        }
        onStartDrill?.let { DrillCard(lastDrill, it, read = drillRead, onRetry = onRetryDrill) }
        onStartKeys?.let { DrillCard(lastKeys, it, keys = true, read = keysRead, onRetry = onRetryKeys) }
        onStartEar?.let { EarCard(lastEar, it, read = earRead, onRetry = onRetryEar) }
        onStartIntervals?.let { IntervalCard(lastInterval, it, read = intervalRead, onRetry = onRetryIntervals) }
        onScales?.let { ScalesCard(remember(history) { ScaleProgress.lastLine(history) }, it) }
        if (recent.isNotEmpty()) {
            Text("Recent pieces", style = MaterialTheme.typography.titleMedium)
            Card(Modifier.fillMaxWidth()) {
                recent.forEachIndexed { i, s ->
                    if (i > 0) HorizontalDivider()
                    val best = history.filter { it.scoreId == AppCore.historyId(s) }.maxOfOrNull { it.stars } ?: 0
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onOpen(s) }
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 16.dp)
                            .testTag("recent-${s.asset}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(s.piece?.title?.inLanguage(LibraryAssets.chinese) ?: s.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        StarsRow(best, size = 16)
                    }
                }
            }
        }
    }
}

/** History: every practised piece, newest first; a piece opens its sessions (docs/ux.md "History"). */
@Composable
fun HistoryOverview(
    history: List<HistoryEntry>,
    onOpen: (scoreId: String, title: String) -> Unit,
    modifier: Modifier = Modifier,
    zone: ZoneId = ZoneId.systemDefault(),
    drills: List<DrillRecord> = emptyList(),
    keys: List<DrillRecord> = emptyList(),
    ears: List<EarRecord> = emptyList(),
    intervals: List<IntervalRecord> = emptyList(),
) {
    val pieces =
        remember(history) {
            history.groupBy { it.scoreId }.values.sortedByDescending { e -> e.maxOf { it.finishedAtMs } }
        }
    val date = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
    if (pieces.isEmpty() && drills.isEmpty() && keys.isEmpty() && ears.isEmpty() && intervals.isEmpty()) {
        Box(modifier.padding(24.dp).testTag("historyOverview")) {
            Text("No practice yet. Sessions you finish or stop are kept here.")
        }
        return
    }
    LazyColumn(modifier.padding(horizontal = 16.dp).testTag("historyOverview")) {
        items(pieces, key = { it.first().scoreId }) { entries ->
            val last = entries.maxBy { it.finishedAtMs }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { onOpen(last.scoreId, last.scoreTitle) }
                    .heightIn(min = 64.dp)
                    .padding(vertical = 8.dp)
                    .testTag("historyPiece-${last.scoreId}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(last.scoreTitle, style = MaterialTheme.typography.titleMedium)
                    val day = Instant.ofEpochMilli(last.finishedAtMs).atZone(zone).toLocalDate()
                    Text(
                        "${entries.size} session${if (entries.size == 1) "" else "s"} · last ${date.format(day)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                StarsRow(entries.maxOf { it.stars }, size = 16)
            }
            HorizontalDivider()
        }
        for ((title, sets, bank, tag) in listOf(
            DrillSection("Note reading", drills, DrillLevels, "historyDrill"),
            DrillSection("Finding keys", keys, KeyLevels, "historyKeys"),
        )) {
            if (sets.isEmpty()) continue
            item(key = "${tag}Header") {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 20.dp, bottom = 4.dp))
            }
            items(sets.take(DRILLS_SHOWN)) { set ->
                val day = Instant.ofEpochMilli(set.finishedAtMs).atZone(zone).toLocalDate()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(vertical = 6.dp)
                        .testTag(tag),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(date.format(day), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text("${set.answered} · ${drillLine(set, bank)}", style = MaterialTheme.typography.bodyMedium)
                }
                HorizontalDivider()
            }
        }
        if (ears.isNotEmpty()) {
            item(key = "historyEarHeader") {
                Text("Play it back", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 20.dp, bottom = 4.dp))
            }
            items(ears.take(DRILLS_SHOWN)) { set ->
                val day = Instant.ofEpochMilli(set.finishedAtMs).atZone(zone).toLocalDate()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(vertical = 6.dp)
                        .testTag("historyEar"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(date.format(day), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(earLine(set), style = MaterialTheme.typography.bodyMedium)
                }
                HorizontalDivider()
            }
        }
        if (intervals.isNotEmpty()) {
            item(key = "historyIntervalsHeader") {
                Text("Intervals and chords", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 20.dp, bottom = 4.dp))
            }
            val accuracy = IntervalAccuracy.of(intervals)
            if (accuracy.isNotEmpty()) {
                item(key = "historyIntervalAccuracy") {
                    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("historyIntervalAccuracy")) {
                        accuracy.forEach { a ->
                            Text(accuracyLine(a), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            items(intervals.take(DRILLS_SHOWN)) { set ->
                val day = Instant.ofEpochMilli(set.finishedAtMs).atZone(zone).toLocalDate()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(vertical = 6.dp)
                        .testTag("historyIntervals"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(date.format(day), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(intervalLine(set), style = MaterialTheme.typography.bodyMedium)
                }
                HorizontalDivider()
            }
        }
    }
}

private const val DRILLS_SHOWN = 50

/** One drill's sets in History, under [title]; its rows are tagged [tag]. */
private data class DrillSection(
    val title: String,
    val sets: List<DrillRecord>,
    val bank: DrillBank,
    val tag: String,
)

/** A titled group on the settings screen. */
@Composable
fun SettingsSection(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

/** The profiles part of Settings: who plays, switching and managing them. */
@Composable
fun ProfilesSettings(
    state: ProfilesState,
    onSwitch: () -> Unit,
    onManage: () -> Unit,
) {
    val list = state.list ?: return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            list.profiles.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Avatar(p, 28.dp)
                    Text(p.nickname, Modifier.weight(1f))
                    if (p.id == list.activeId) Text("Playing now", style = MaterialTheme.typography.labelMedium)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onSwitch, enabled = list.profiles.size > 1, modifier = Modifier.testTag("settingsSwitchProfile")) {
                    Text("Switch profile")
                }
                TextButton(onClick = onManage, modifier = Modifier.testTag("manageProfiles")) { Text("Manage profiles") }
            }
        }
    }
}

/** Settings: piano, profiles, display and about (docs/ux.md "Settings"). */
@Composable
fun SettingsScreen(
    piano: @Composable () -> Unit,
    profiles: @Composable () -> Unit,
    onLicenses: () -> Unit,
    modifier: Modifier = Modifier,
    fingering: FingeringDisplay = FingeringDisplay.KEY_NOTES,
    onFingering: (FingeringDisplay) -> Unit = {},
    developer: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("settings"),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        SettingsSection("Piano") { piano() }
        SettingsSection("Profiles") { profiles() }
        SettingsSection("Display") {
            Text(
                "Light or dark follows the system setting. Zoom the score with pinch or the zoom buttons while practising.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Column(Modifier.selectableGroup()) {
                Text("Display fingering", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Your fingers and the score's are always shown; suggested ones are grey. Tap a note while practising to set its finger.",
                    style = MaterialTheme.typography.bodySmall,
                )
                for (choice in FingeringDisplay.entries) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(choice == fingering, role = Role.RadioButton, onClick = { onFingering(choice) })
                            .testTag("fingering-${choice.name}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = choice == fingering, onClick = null)
                        Column(Modifier.padding(start = 8.dp)) {
                            Text(choice.label, style = MaterialTheme.typography.bodyMedium)
                            Text(choice.hint, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        SettingsSection("About") {
            Text("Piano Coach · ${versionText()} · $COPYRIGHT", style = MaterialTheme.typography.bodyMedium)
            Text("Practice data stays on this device.", style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = onLicenses, modifier = Modifier.testTag("openLicenses")) { Text("About and third-party notices") }
        }
        developer?.let { SettingsSection("Simulated piano (debug builds)") { it() } }
    }
}

/** How a [FingeringDisplay] choice is named in Settings and the practice menu. */
val FingeringDisplay.label: String
    get() =
        when (this) {
            FingeringDisplay.OFF -> "Off"
            FingeringDisplay.KEY_NOTES -> "Key notes"
            FingeringDisplay.ALL -> "All"
        }

private val FingeringDisplay.hint: String
    get() =
        when (this) {
            FingeringDisplay.OFF -> "No fingering"
            FingeringDisplay.KEY_NOTES -> "Suggestions at phrase starts, after rests and where the hand moves"
            FingeringDisplay.ALL -> "A suggestion on every note"
        }
