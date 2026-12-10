package io.github.lingshf.pianocoach.score

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import pianocoach.score.ExpectedEvent
import pianocoach.score.ExpectedEventBuilder
import pianocoach.score.FingerMark
import pianocoach.score.FingeredNote
import pianocoach.score.Fingering
import pianocoach.score.FingeringDisplay
import pianocoach.score.HandSelection
import pianocoach.score.ImportDetails
import pianocoach.score.LibraryCatalog
import pianocoach.score.LibraryPiece
import pianocoach.score.PageLayout
import pianocoach.score.PerformanceScore
import pianocoach.score.PlayedMeasure
import pianocoach.score.PreparedScore
import pianocoach.score.PrivateLibrary
import pianocoach.score.RendererXml
import pianocoach.score.Scales
import pianocoach.score.ScoreImport
import pianocoach.score.ScoreRejectedException
import pianocoach.score.TempoPoint
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream
import kotlin.math.abs

/**
 * A bundled score ([asset] in the APK) or one the user imported ([asset] in app storage).
 * [attribution] is the credit line shown with a bundled third-party piece (AN17); [piece] is its
 * library record (D12): an imported score's comes from its import details, and a bundled one outside
 * the catalog has none ("Unrated").
 */
data class ScoreInfo(
    val asset: String,
    val title: String,
    val imported: Boolean = false,
    val attribution: String? = null,
    val piece: LibraryPiece? = null,
    /**
     * Its saved details exist but could not be read: they are kept, and the file's own are shown
     * until new ones are saved (which sets the unreadable file aside, never deletes it).
     */
    val detailsUnreadable: Boolean = false,
) {
    /** An imported score with its library details: titled in the app's language, with a library record. */
    fun withDetails(details: ImportDetails) = copy(title = details.shownTitle(LibraryAssets.chinese), piece = details.piece("imported:$asset"))

    /** A piece read in place from the private scores folder (docs/ux.md). */
    val isPrivate: Boolean get() = !imported && piece?.source == PrivateLibrary.SOURCE

    /** The details to edit for an imported score. */
    val details: ImportDetails?
        get() = piece?.takeIf { imported }?.let { ImportDetails(it.title, it.composer, it.level, it.tags) }
}

/**
 * A loaded score: everything Practice and Playback need, independent of layout. Open for test scores.
 *
 * With [performance] (R8, read from the MusicXML) the expected events, measures and tempo come from
 * it in performance order, and Verovio's [timemap] and [mei] (written order) only supply the engraved
 * note ids and the demo's sounds. Without it everything comes from Verovio (R1).
 */
open class LoadedScore(
    val info: ScoreInfo,
    val timemap: List<ExpectedEventBuilder.TimemapEntry>,
    val mei: ExpectedEventBuilder.MeiIndex,
    val pitches: Map<String, Int>,
    val performance: PerformanceScore? = null,
) {
    private val linked = HashMap<HandSelection, List<ExpectedEvent>>()

    open fun events(hands: HandSelection): List<ExpectedEvent> =
        performance?.let { p ->
            synchronized(linked) { linked.getOrPut(hands) { EngravedNotes.link(p.events(hands), timemap, mei, pitches, hands) } }
        } ?: ExpectedEventBuilder.build(timemap, mei, hands) { pitches[it] }

    open val measures: IntRange
        get() =
            performance?.measures?.takeIf { it.isNotEmpty() }?.let { m -> m.minOf { it.measure }..m.maxOf { it.measure } }
                ?: (mei.notes.values.minOf { it.measureNumber }..mei.notes.values.maxOf { it.measureNumber })

    /** The played measures in performance order (R8.5); one per written measure without [performance]. */
    val played: List<PlayedMeasure>? get() = performance?.measures

    /** How often measure [number] is played (R8.10 `fromOccurrence` runs 1 to this). */
    fun occurrences(number: Int): Int = performance?.measures?.count { it.measure == number }?.coerceAtLeast(1) ?: 1

    /**
     * The played measures for the count-in and metronome (R14.1): [played], or for a plain score one
     * occurrence per written measure, starting where its events say (else after the one before).
     */
    val playedMeasures: List<PlayedMeasure> by lazy {
        played?.takeIf { it.isNotEmpty() } ?: run {
            val starts =
                events(HandSelection.BOTH)
                    .groupBy { it.measure }
                    .mapValues { (_, es) -> es.minOf { it.quarter - (it.beat - 1.0) } }
            var next = 0.0
            measureQuarters.entries.sortedBy { it.key }.mapIndexed { i, (m, length) ->
                val start = starts[m] ?: next
                next = start + length
                PlayedMeasure(m, 1, start, length, i)
            }
        }
    }

    /** Quarters in each measure of the whole score (tempo-mode count-in, R6.3). */
    val measureQuarters: Map<Int, Double> by lazy {
        performance?.measures?.groupBy { it.measure }?.mapValues { it.value.first().length }
            ?: ExpectedEventBuilder.measureQuarters(timemap, mei)
    }

    /** The length in quarters of the measure [event] is played in, for the count-in (R6.3, R8.9). */
    fun measureQuartersAt(event: ExpectedEvent): Double? =
        performance?.measures?.lastOrNull { it.quarter <= event.quarter + 1e-6 }?.length ?: measureQuarters[event.measure]

    /** The tempo map (R8.7); one point at the marked tempo (R6.1) without [performance]. */
    val tempoMap: List<TempoPoint> by lazy {
        performance?.tempoMap ?: listOf(TempoPoint(0.0, ExpectedEventBuilder.markedBpm(timemap)))
    }

    /** The engraved measure [event] is in: that of its notes, else its written measure (R8.11). */
    fun measureIdOf(event: ExpectedEvent?): String? {
        event ?: return null
        return event.noteIds.firstNotNullOfOrNull { mei.notes[it]?.measureId } ?: mei.measureOrder.getOrNull(event.measureIndex)
    }
}

/** Finds the engraved notes of R8 events in Verovio's written-order timemap. */
object EngravedNotes {
    private const val EPS = 1e-3

    /**
     * Gives each event the ids of the notes Verovio engraved in its written measure
     * ([ExpectedEvent.measureIndex]) with its pitches, plus those written together with them (an
     * arpeggio's later notes, R8.4). A pitch is matched at the event's beat; where Verovio puts it
     * elsewhere (a principal note it delays after grace notes, a cadenza whose written durations do
     * not add up) the measure's remaining notes of that pitch are paired with its remaining beats in
     * order, each to the nearest. Grace notes are not events and are never matched; a cross-staff
     * note belongs to the staff it is drawn on. An event Verovio has no such notes for keeps none.
     */
    fun link(
        events: List<ExpectedEvent>,
        timemap: List<ExpectedEventBuilder.TimemapEntry>,
        mei: ExpectedEventBuilder.MeiIndex,
        pitches: Map<String, Int>,
        hands: HandSelection,
    ): List<ExpectedEvent> {
        fun usable(note: String): Boolean {
            val n = mei.notes[note] ?: return false
            return n.staff in hands.staves && !n.tieEnd && !n.grace
        }
        val start = HashMap<String, Double>()
        timemap.forEach { e -> e.measureOn?.let { start.putIfAbsent(it, e.qstamp) } }
        // Per measure and pitch: the onsets (quarters after the measure start) with their notes.
        val onsets = HashMap<String, HashMap<Int, MutableList<Pair<Double, MutableList<String>>>>>()
        val order = HashMap<String, Int>()
        for (e in timemap.sortedBy { it.qstamp }) {
            for (id in e.on) {
                if (order.putIfAbsent(id, order.size) != null || !usable(id)) continue
                val n = mei.notes.getValue(id)
                val pitch = pitches[id] ?: continue
                val s = start[n.measureId] ?: continue
                val q = e.qstamp - s
                val list = onsets.getOrPut(n.measureId) { HashMap() }.getOrPut(pitch) { ArrayList() }
                list.firstOrNull { abs(it.first - q) < EPS }?.second?.add(id) ?: list.add(q to mutableListOf(id))
            }
        }
        // (measure index, beat key, pitch) -> engraved notes.
        val found = HashMap<Triple<Int, Long, Int>, List<String>>()
        for ((index, group) in events.groupBy { it.measureIndex }) {
            val measure = mei.measureOrder.getOrNull(index) ?: continue
            val byPitch = onsets[measure] ?: continue
            for (pitch in group.flatMap { it.pitches }.toSet()) {
                val notes = byPitch[pitch] ?: continue
                val beats =
                    group
                        .filter { pitch in it.pitches }
                        .map { it.beat - 1 }
                        .distinctBy(::key)
                        .sorted()
                val chosen = arrayOfNulls<Pair<Double, MutableList<String>>>(beats.size)
                val used = HashSet<Int>()
                beats.forEachIndexed { i, b ->
                    val k = notes.indexOfFirst { abs(it.first - b) < EPS }
                    if (k >= 0) {
                        chosen[i] = notes[k]
                        used += k
                    }
                }
                var previous = Double.NEGATIVE_INFINITY
                beats.forEachIndexed { i, b ->
                    chosen[i]?.let {
                        previous = it.first
                        return@forEachIndexed
                    }
                    val next = (i + 1 until beats.size).firstNotNullOfOrNull { chosen[it] }?.first ?: Double.POSITIVE_INFINITY
                    val k =
                        notes.indices
                            .filter { it !in used && notes[it].first > previous + EPS && notes[it].first < next - EPS }
                            .minByOrNull { abs(notes[it].first - b) }
                            ?: return@forEachIndexed
                    chosen[i] = notes[k]
                    used += k
                    previous = notes[k].first
                }
                beats.forEachIndexed { i, b -> chosen[i]?.let { found[Triple(index, key(b), pitch)] = it.second } }
            }
        }
        return events.map { ev ->
            val ids = ev.pitches.flatMap { found[Triple(ev.measureIndex, key(ev.beat - 1), it)].orEmpty() }.sortedBy { order[it] }
            val with = ids.flatMap { mei.together[it].orEmpty() }.filter { usable(it) && pitches[it] in ev.pitches }
            ev.copy(noteIds = (ids + with).distinct())
        }
    }

    private fun key(beat: Double): Long = Math.round(beat * 1e4)
}

/** One engraved page; [svg] comes straight from Verovio, [layout] says where its systems and measures are. */
data class ScorePage(val svg: String, val layout: PageLayout = PageLayout.EMPTY) {
    companion object {
        /** Engraved pages with their layouts; a page that cannot be followed fails the engraving, saying which. */
        fun of(svgs: List<String>): List<ScorePage> = svgs.mapIndexed { i, svg -> of(i + 1, svg) }

        /** Page [number] (from 1) with its layout, as [of] gives it. */
        fun of(
            number: Int,
            svg: String,
        ): ScorePage {
            val layout =
                try {
                    PageLayout.parse(svg)
                } catch (e: IllegalArgumentException) {
                    throw IllegalStateException("Could not lay out page $number of the score: ${e.message}", e)
                }
            return ScorePage(svg, layout)
        }
    }
}

/** The private scores folder (docs/ux.md): how many [pieces] it added, or why none could be ([error]). */
data class PrivateFolderState(
    val name: String,
    val pieces: Int,
    val error: String? = null,
)

/** The fingering drawn on a score (docs/fingering.md): which is shown and the user's [marks] by note index. */
data class FingeringView(
    val display: FingeringDisplay,
    val marks: Map<Int, FingerMark> = emptyMap(),
) {
    val show: Boolean get() = display != FingeringDisplay.OFF

    companion object {
        val OFF = FingeringView(FingeringDisplay.OFF)
    }
}

/** What the app needs from the Score context; [ScoreEngine] is the Verovio implementation. */
interface ScoreBackend {
    suspend fun listScores(): List<ScoreInfo>

    /** The bundled library catalog (D12), or null without one. */
    suspend fun catalog(): LibraryCatalog? = null

    suspend fun load(info: ScoreInfo): LoadedScore

    /** Loads [info] drawn with [fingering]; note and measure ids do not depend on it. */
    suspend fun load(
        info: ScoreInfo,
        fingering: FingeringView,
    ): LoadedScore = load(info)

    /** The pitched note with [noteId] in [score] as drawn with [fingering], or null when it has none. */
    suspend fun noteAt(
        score: LoadedScore,
        noteId: String,
        fingering: FingeringView,
    ): FingeredNote? = null

    /**
     * Checks and copies a user's MusicXML or MXL file into app storage (AN9); [displayName] gives
     * the file name the user picked. Both lambdas may block (a document provider can be remote), so
     * they are called off the main thread. Throws [pianocoach.score.ScoreImportException] if it is
     * not a score.
     */
    suspend fun importScore(
        displayName: () -> String,
        open: () -> InputStream,
    ): ScoreInfo

    /**
     * Chooses the private scores folder ([uri], a persisted SAF tree) or forgets it (null); the
     * next [listScores] reads its pieces in place.
     */
    suspend fun setPrivateFolder(uri: String?) {}

    /** The private scores folder as the last [listScores] found it; null when none is chosen. */
    fun privateFolder(): PrivateFolderState? = null

    /**
     * Saves the library details of an imported score (docs/ux.md) and returns it with them; the
     * score itself stays as it is.
     */
    suspend fun saveDetails(
        info: ScoreInfo,
        details: ImportDetails,
    ): ScoreInfo = info.withDetails(details)

    /**
     * Removes an imported score; bundled scores stay and a copy that is already gone is fine.
     * Throws if the copy is still there afterwards.
     */
    suspend fun deleteScore(info: ScoreInfo)

    /** Lays out [score] for a viewport of [widthDp] x [heightDp]. */
    suspend fun render(
        score: LoadedScore,
        widthDp: Int,
        heightDp: Int,
        scale: Int,
    ): List<ScorePage>

    /** Lays out [score] drawn with [fingering]. */
    suspend fun render(
        score: LoadedScore,
        widthDp: Int,
        heightDp: Int,
        scale: Int,
        fingering: FingeringView,
    ): List<ScorePage> = render(score, widthDp, heightDp, scale)

    /** Engraves one small MEI snippet (a note reading prompt, AN40) as SVG; null where nothing can engrave. */
    suspend fun engraveMei(
        mei: String,
        scale: Int,
    ): String? = null
}

/**
 * Score context on Android: bundled or imported MusicXML → Verovio → expected events and SVG pages.
 * All toolkit calls run on one dedicated thread because Verovio is not thread-safe.
 */
class ScoreEngine(
    private val context: Context,
    private val openFolder: (String) -> ScoreFolder = { TreeFolder(context.contentResolver, Uri.parse(it)) },
) : ScoreBackend {
    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "verovio") }.asCoroutineDispatcher()
    private var toolkit: VerovioToolkit? = null

    /** Engraves note reading prompts, so the practice score in [toolkit] is never reloaded for them. */
    private var drillToolkit: VerovioToolkit? = null

    /** The score the toolkit holds now; only touched on [thread]. */
    private var current: LoadedScore? = null

    /** User scores: app-private storage only, never the repo or a build artifact. */
    private val importDir = File(context.filesDir, IMPORT_DIR)
    private val importLock = Mutex()

    private var loadedCatalog: LibraryCatalog? = null

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Volatile private var privateState: PrivateFolderState? = null

    override suspend fun catalog(): LibraryCatalog? =
        withContext(Dispatchers.IO) {
            loadedCatalog ?: LibraryAssets.read(context.assets)?.also { loadedCatalog = it }
        }

    override suspend fun listScores(): List<ScoreInfo> =
        withContext(Dispatchers.IO) {
            val pieces = catalog()?.let(LibraryAssets::byAsset).orEmpty()
            val order = pieces.keys.withIndex().associate { (i, name) -> name to i }
            val bundled =
                context.assets
                    .list(SCORES_DIR)
                    .orEmpty()
                    .filter { it.endsWith(".musicxml") }
                    // Library order (by level, then catalog order); pieces outside the catalog after them.
                    .sortedWith(compareBy({ pieces[it]?.level ?: Int.MAX_VALUE }, { order[it] ?: Int.MAX_VALUE }, { it }))
                    .map { name ->
                        val piece = pieces[name]
                        val pdmx = BundledScores.byAsset(name)
                        ScoreInfo(
                            name,
                            piece?.title?.inLanguage(LibraryAssets.chinese) ?: pdmx?.title ?: titleOf(readBundled(name)) ?: name.removeSuffix(".musicxml"),
                            attribution = pdmx?.attribution ?: piece?.takeIf { LibraryAssets.isThirdParty(it) }?.attribution,
                            piece = piece,
                        )
                    }
            val imported =
                importLock.withLock {
                    importDir
                        .listFiles { f -> f.isFile && f.name.endsWith(".${ScoreImport.EXTENSION}") }
                        .orEmpty()
                        .map(::importedInfo)
                        .sortedWith(compareBy({ it.title.lowercase() }, { it.asset.removeSuffix(".${ScoreImport.EXTENSION}").lowercase() }))
                }
            bundled + privateScores() + imported
        }

    override suspend fun setPrivateFolder(uri: String?) {
        withContext(Dispatchers.IO) {
            prefs.edit().apply { if (uri == null) remove(PRIVATE_FOLDER) else putString(PRIVATE_FOLDER, uri) }.commit()
        }
    }

    override fun privateFolder() = privateState

    /**
     * The private folder's pieces (docs/ux.md), read in place; none, with the reason in
     * [privateState], when its catalog is missing or wrong (as on Windows).
     */
    private suspend fun privateScores(): List<ScoreInfo> {
        val uri = prefs.getString(PRIVATE_FOLDER, null)
        if (uri == null) {
            privateState = null
            return emptyList()
        }
        val folder = openFolder(uri)
        val name = runCatching { folder.name }.getOrNull() ?: "Private scores"
        return try {
            val shared = catalog() ?: throw IllegalStateException("the app has no library to add them to")
            val text =
                folder.read(listOf(PrivateLibrary.CATALOG_FILE))?.decodeToString() ?: throw IllegalArgumentException("it has no ${PrivateLibrary.CATALOG_FILE}")
            val pieces = PrivateLibrary.load(text, shared) { path -> runCatching { folder.exists(path) }.getOrDefault(false) }
            privateState = PrivateFolderState(name, pieces.size)
            pieces.map { p -> ScoreInfo("$PRIVATE_PREFIX${p.id}", p.title.shown(LibraryAssets.chinese).ifBlank { p.id }, piece = p) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            privateState = PrivateFolderState(name, 0, e.message ?: "it could not be read")
            emptyList()
        }
    }

    private fun readPrivate(info: ScoreInfo): String {
        val uri = prefs.getString(PRIVATE_FOLDER, null) ?: throw IllegalStateException("No private scores folder is chosen")
        val path = info.piece?.file?.let(PrivateLibrary::segments) ?: throw IllegalStateException("Bad score ${info.asset}")
        val data = openFolder(uri).read(path) ?: throw IllegalStateException("${info.title} is no longer in your private scores folder")
        return ScoreImport.musicXml(data)
    }

    override suspend fun importScore(
        displayName: () -> String,
        open: () -> InputStream,
    ): ScoreInfo =
        withContext(Dispatchers.IO) {
            val displayName = displayName()
            val xml = ScoreImport.musicXml(open().use { ScoreImport.readBounded(it) })
            importLock.withLock {
                importDir.mkdirs()
                val name = ScoreImport.storedName(displayName, importDir.list().orEmpty().toSet())
                val target = File(importDir, name)
                val partial = File(importDir, "$name.partial")
                try {
                    partial.writeText(xml)
                    check(partial.renameTo(target)) { "Could not save $name" }
                } finally {
                    partial.delete()
                }
                ScoreInfo(name, target.nameWithoutExtension, imported = true).withDetails(ImportDetails.prefill(xml, target.nameWithoutExtension))
            }
        }

    override suspend fun saveDetails(
        info: ScoreInfo,
        details: ImportDetails,
    ): ScoreInfo =
        withContext(Dispatchers.IO) {
            importLock.withLock {
                val file = importedFile(info)
                check(file.isFile) { "${info.title} is no longer in this app" }
                val unknown = details.unknownTags(catalog())
                require(unknown.isEmpty()) { "these tags are not in the library: ${unknown.joinToString()}" }
                val sidecar = detailsFile(file)
                if (sidecar.exists() && savedDetails(sidecar) == null) setAside(sidecar)
                val partial = File(importDir, "${sidecar.name}.partial")
                try {
                    partial.writeText(details.encode())
                    // renameTo does not replace on every file system.
                    if (!partial.renameTo(sidecar)) {
                        sidecar.delete()
                        check(partial.renameTo(sidecar)) { "Could not save the details of ${info.title}" }
                    }
                } finally {
                    partial.delete()
                }
                info.copy(detailsUnreadable = false).withDetails(details)
            }
        }

    /**
     * An imported score with its saved details. Only a score imported before details existed (no
     * sidecar) is prefilled from its file silently; an existing sidecar that cannot be read is kept
     * and the score is marked [ScoreInfo.detailsUnreadable].
     */
    private fun importedInfo(file: File): ScoreInfo {
        val info = ScoreInfo(file.name, file.nameWithoutExtension, imported = true)
        val sidecar = detailsFile(file)
        val prefill = { ImportDetails.prefill(file.readText(), file.nameWithoutExtension) }
        if (!sidecar.exists()) return info.withDetails(prefill())
        return savedDetails(sidecar)?.let(info::withDetails) ?: info.copy(detailsUnreadable = true).withDetails(prefill())
    }

    private fun savedDetails(sidecar: File): ImportDetails? = runCatching { ImportDetails.decode(sidecar.readText()) }.getOrNull()

    /** Moves unreadable details to a free `.unreadable` name beside them, so a save never overwrites them. */
    private fun setAside(sidecar: File) {
        val target =
            generateSequence(1) { it + 1 }
                .map { n -> File(importDir, sidecar.name + (if (n == 1) ".unreadable" else ".unreadable-$n")) }
                .first { !it.exists() }
        if (!sidecar.renameTo(target)) throw IOException("the unreadable saved details could not be set aside")
    }

    private fun detailsFile(score: File) = File(importDir, "${score.name}.$DETAILS_EXTENSION")

    override suspend fun deleteScore(info: ScoreInfo) {
        if (!info.imported) return
        withContext(Dispatchers.IO) {
            importLock.withLock {
                val file = importedFile(info)
                if (!file.delete() && file.exists()) throw IOException("the stored copy could not be removed")
                detailsFile(file).delete()
            }
        }
    }

    private fun readBundled(name: String): String =
        context.assets
            .open("$SCORES_DIR/$name")
            .bufferedReader()
            .use { it.readText() }

    /** Only a plain name inside [importDir]; never a path that leaves it. */
    private fun importedFile(info: ScoreInfo): File {
        val file = File(importDir, info.asset)
        require(file.parentFile == importDir && info.asset.endsWith(".${ScoreImport.EXTENSION}") && !info.asset.contains('/') && !info.asset.contains('\\')) {
            "Bad score ${info.asset}"
        }
        return file
    }

    /** The MusicXML the toolkit holds now; only touched on [thread]. */
    private var heldXml: String? = null

    /** The last score read and the last fingering drawn on it; only touched on [thread]. */
    private var rawCache: Pair<ScoreInfo, String>? = null
    private var drawnCache: Triple<String, FingeringView, String>? = null

    private fun raw(info: ScoreInfo): String = rawCache?.takeIf { it.first == info }?.second ?: read(info).also { rawCache = info to it }

    /** [xml] with ids on every note and measure and [fingering] drawn; the score as it is if that fails. */
    private fun drawn(
        xml: String,
        fingering: FingeringView,
    ): String {
        drawnCache?.let { (x, f, d) -> if (x === xml && f == fingering) return d }
        val d = runCatching { Fingering.decorate(xml, fingering.marks, fingering.display) }.getOrDefault(xml)
        drawnCache = Triple(xml, fingering, d)
        return d
    }

    override suspend fun load(info: ScoreInfo): LoadedScore = load(info, FingeringView.OFF)

    override suspend fun load(
        info: ScoreInfo,
        fingering: FingeringView,
    ): LoadedScore =
        withContext(thread) {
            rawCache = null
            val raw = raw(info)
            // One parse gives the drawn score, the performance and the engraver's copy (AN35).
            // R8: performance order, tempo map and piano part; a score it cannot expand is not loaded.
            val prepared =
                try {
                    PreparedScore.of(raw, fingering.marks, fingering.display)
                } catch (e: ScoreRejectedException) {
                    throw practiseError(e)
                }
            drawnCache = Triple(raw, fingering, prepared.drawn)
            val xml = prepared.drawn
            // The performance is read while Verovio engraves (AN35); a rejected score still fails the load.
            val (engraved, performance) =
                readWhile({ prepared.performance }) {
                    val tk = loadInto(info, xml, prepared.engraved)
                    Triple(tk, ExpectedEventBuilder.parseTimemap(tk.renderToTimemap(TIMEMAP_OPTIONS)), tk.getMei())
                }
            val (tk, timemap, meiXml) = engraved
            val mei = ExpectedEventBuilder.parseMei(meiXml, performance?.pianoPartId)
            // Read from the MEI in one pass (AN35); Verovio's own lookup searches the whole score per note.
            val pitches =
                timemap.asSequence().flatMap { it.on }.distinct().associateWith { id ->
                    mei.pitchOf(id) ?: Json
                        .parseToJsonElement(tk.getMidiValuesForElement(id))
                        .jsonObject
                        .getValue("pitch")
                        .jsonPrimitive.int
                }
            LoadedScore(info, timemap, mei, pitches, performance).also { current = it }
        }

    /** Verovio's own pitch for each of [ids] in the loaded score; tests check the MEI pitches against it. */
    internal suspend fun verovioPitches(ids: Collection<String>): Map<String, Int> =
        withContext(thread) {
            val tk = toolkit()
            // Verovio 6.4.1 gives a note no MIDI values until the timemap is built (AN38): after load it is,
            // but a reload for another fingering in render leaves the new document without one.
            tk.renderToTimemap(TIMEMAP_OPTIONS)
            ids.associateWith { id ->
                Json
                    .parseToJsonElement(tk.getMidiValuesForElement(id))
                    .jsonObject
                    .getValue("pitch")
                    .jsonPrimitive.int
            }
        }

    /** The MusicXML of [info]. */
    internal fun read(info: ScoreInfo): String =
        when {
            info.imported -> importedFile(info).readText()
            info.isPrivate -> readPrivate(info)
            else -> Scales.parseId(info.asset)?.let { (key, octaves) -> Scales.musicXml(key, octaves) } ?: readBundled(info.asset)
        }

    private fun loadInto(
        info: ScoreInfo,
        xml: String = read(info),
        engraved: String = RendererXml.prepare(xml),
    ): VerovioToolkit {
        val tk = toolkit()
        current = null
        heldXml = null
        tk.setOptions("""{"xmlIdSeed": 1}""")
        // The engraver gets consistent staff counts (R8 reads the original).
        check(tk.loadData(engraved)) { "Verovio could not load ${info.asset}" }
        heldXml = xml
        return tk
    }

    override suspend fun render(
        score: LoadedScore,
        widthDp: Int,
        heightDp: Int,
        scale: Int,
    ): List<ScorePage> = render(score, widthDp, heightDp, scale, FingeringView.OFF)

    override suspend fun render(
        score: LoadedScore,
        widthDp: Int,
        heightDp: Int,
        scale: Int,
        fingering: FingeringView,
    ): List<ScorePage> =
        withContext(thread) {
            val xml = drawn(raw(score.info), fingering)
            // A newer load or another fingering may have replaced the toolkit's score; ids stay the same on reload.
            val tk = if (current === score && heldXml == xml) toolkit() else loadInto(score.info, xml).also { current = score }
            val options =
                """{"scale": $scale, "pageWidth": ${widthDp * 100 / scale}, "pageHeight": ${heightDp * 100 / scale},
            |"adjustPageHeight": true, "breaks": "auto", "header": "none", "footer": "none", "svgViewBox": true,
            |"pageMarginLeft": 20, "pageMarginRight": 20, "pageMarginTop": 20, "pageMarginBottom": 20,
            |"svgAdditionalAttribute": ["fing@startid"]}
                """.trimMargin()
            tk.setOptions(options)
            tk.redoLayout("{}")
            val colors = if (fingering.show) Fingering.colors(xml) else emptyMap()
            // Only Verovio's thread draws; each page is coloured and laid out on another while it draws the next (AN35).
            supervisorScope {
                (1..tk.pageCount)
                    .map { n ->
                        val svg = tk.renderToSvg(n)
                        async(Dispatchers.Default) { ScorePage.of(n, Fingering.colorSvg(svg, colors)) }
                    }.map { it.await() }
            }
        }

    override suspend fun noteAt(
        score: LoadedScore,
        noteId: String,
        fingering: FingeringView,
    ): FingeredNote? = withContext(thread) { Fingering.noteOf(drawn(raw(score.info), fingering), noteId) }

    override suspend fun engraveMei(
        mei: String,
        scale: Int,
    ): String? =
        withContext(thread) {
            val tk = drillToolkit ?: VerovioToolkit(unpackResources().absolutePath).also { drillToolkit = it }
            tk.setOptions(
                """{"scale": $scale, "adjustPageWidth": true, "adjustPageHeight": true, "header": "none", "footer": "none",
                |"svgViewBox": true, "pageMarginLeft": 10, "pageMarginRight": 10, "pageMarginTop": 10, "pageMarginBottom": 10}
                """.trimMargin(),
            )
            check(tk.loadData(mei)) { "Verovio could not engrave the prompt" }
            tk.renderToSvg(1)
        }

    private fun toolkit(): VerovioToolkit = toolkit ?: VerovioToolkit(unpackResources().absolutePath).also { toolkit = it }

    /** Verovio reads its fonts from a directory, so the bundled data is copied out of the APK once. */
    private fun unpackResources(): File {
        val dir = File(context.filesDir, "verovio-$VEROVIO_VERSION")
        val marker = File(dir, ".complete")
        if (marker.exists()) return dir
        dir.deleteRecursively()
        dir.mkdirs()
        val root = dir.canonicalFile
        ZipInputStream(context.assets.open(DATA_ZIP).buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val out = File(dir, entry.name).canonicalFile
                require(out.path.startsWith(root.path + File.separator)) { "Bad entry ${entry.name}" }
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zip.copyTo(it) }
                }
            }
        }
        marker.writeText("ok")
        return dir
    }

    companion object {
        const val VEROVIO_VERSION = "6.4.1"
        private const val SCORES_DIR = "scores"
        private const val IMPORT_DIR = "imported"
        private const val DETAILS_EXTENSION = "details.json"
        private const val PREFS = "scores"
        private const val PRIVATE_FOLDER = "privateFolder"
        const val PRIVATE_PREFIX = "private:"
        private const val DATA_ZIP = "verovio-data.zip"
        private const val TIMEMAP_OPTIONS = """{"includeMeasures": true, "includeRests": false}"""

        fun titleOf(musicXml: String): String? =
            Regex("<(work-title|movement-title)>([^<]+)</")
                .find(musicXml)
                ?.groupValues
                ?.get(2)
                ?.trim()
    }
}

/** Why a score R8 rejects cannot be loaded. */
internal fun practiseError(e: ScoreRejectedException) = IllegalStateException("This score cannot be practised: ${e.message}", e)

/**
 * Runs [work] while [read] runs on another thread (AN35). A [ScoreRejectedException] from [read] stays in
 * that child, so it neither cancels [work] nor escapes unwrapped; it fails as [practiseError] after [work].
 */
internal suspend fun <W, P> readWhile(
    read: () -> P,
    work: suspend () -> W,
): Pair<W, P> =
    coroutineScope {
        val reading =
            async(Dispatchers.Default) {
                try {
                    Result.success(read())
                } catch (e: ScoreRejectedException) {
                    Result.failure(e)
                }
            }
        val done = work()
        done to reading.await().getOrElse { throw practiseError(it as ScoreRejectedException) }
    }
