package io.github.lingshf.pianocoach.history

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pianocoach.profile.ProfileList
import pianocoach.profile.Profiles
import java.io.File
import java.io.IOException

/** Where the profiles and each profile's own history are kept (D11). Local only; nothing is uploaded. */
interface ProfileStore {
    /** The saved profiles, creating the default one (with any history from before profiles) on first use. */
    suspend fun load(): ProfileList

    suspend fun save(list: ProfileList)

    /** The history of one profile; no other profile reads or writes it. */
    fun history(id: String): HistoryStore

    /** The practice settings of one profile's pieces (AN31); no other profile reads or writes them. */
    fun settings(id: String): PieceSettingsStore

    /** The note reading sets of one profile (AN40); no other profile reads or writes them. */
    fun drills(id: String): DrillStore

    /** The keyboard geography sets of one profile (AN41), kept apart from its note reading sets. */
    fun keyDrills(id: String): DrillStore

    /** The profile's recorded takes (AN42). */
    fun takes(id: String): TakeStore

    /** The Play it back sets of one profile (AN45), kept apart from its other drills. */
    fun ears(id: String): EarStore

    /** The Intervals and chords sets of one profile (AN49), kept apart from its other drills. */
    fun intervals(id: String): IntervalStore

    /** Removes the history, the practice settings, the drill sets and the takes of a deleted profile. */
    suspend fun deleteHistory(id: String)
}

/** Keeps nothing on disk; for tests. One default profile, whose history is [first]. */
class MemoryProfileStore(
    first: HistoryStore = MemoryHistoryStore(),
    var list: ProfileList = ProfileList(listOf(Profiles.legacyDefault()), null),
) : ProfileStore {
    val histories = mutableMapOf(Profiles.DEFAULT_ID to first)

    override suspend fun load() = list

    override suspend fun save(list: ProfileList) {
        this.list = list
    }

    override fun history(id: String) = histories.getOrPut(id) { MemoryHistoryStore() }

    val settings = mutableMapOf<String, MemoryPieceSettingsStore>()

    override fun settings(id: String) = settings.getOrPut(id) { MemoryPieceSettingsStore() }

    val drills = mutableMapOf<String, MemoryDrillStore>()

    override fun drills(id: String) = drills.getOrPut(id) { MemoryDrillStore() }

    val keyDrills = mutableMapOf<String, MemoryDrillStore>()

    override fun keyDrills(id: String) = keyDrills.getOrPut(id) { MemoryDrillStore() }

    val takes = mutableMapOf<String, MemoryTakeStore>()

    override fun takes(id: String) = takes.getOrPut(id) { MemoryTakeStore() }

    val ears = mutableMapOf<String, MemoryEarStore>()

    override fun ears(id: String) = ears.getOrPut(id) { MemoryEarStore() }

    val intervals = mutableMapOf<String, MemoryIntervalStore>()

    override fun intervals(id: String) = intervals.getOrPut(id) { MemoryIntervalStore() }

    override suspend fun deleteHistory(id: String) {
        histories.remove(id)
        settings.remove(id)
        drills.remove(id)
        keyDrills.remove(id)
        takes.remove(id)
        ears.remove(id)
        intervals.remove(id)
    }
}

/**
 * `profiles.json` and one `history-<id>.json` per profile in the app's private files directory.
 *
 * - First start with profiles: an existing `history.json` is renamed to the default profile's file
 *   before the list is written, so a crash in between simply repeats the move; nothing is lost.
 * - A list that cannot be read is set aside (`profiles.json.unreadable…`) and rebuilt from the
 *   history files on disk, so every profile's history stays reachable. A missing list with
 *   history files on disk (a rebuild whose write failed) is rebuilt the same way.
 * - Each profile's practice settings are in `settings-<id>.json`, its note reading sets in
 *   `drills-<id>.json`, its keyboard geography sets in `keys-<id>.json`, its Play it back sets in
 *   `ear-<id>.json`, its Intervals and chords sets in `intervals-<id>.json` and its takes in the folder `takes-<id>/`, all removed with its history.
 * - A history file is never removed because its profile is not listed; a deleted profile's file
 *   goes after the list without it is saved, so a failed save never loses a listed history.
 */
class FileProfileStore(
    private val dir: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ProfileStore {
    private val listFile = File(dir, "profiles.json")
    private val legacy = File(dir, "history.json")

    private fun historyFile(id: String): File {
        require(id.matches(Regex("[A-Za-z0-9-]{1,64}"))) { "Bad profile id" }
        return File(dir, "history-$id.json")
    }

    private fun historyIds() =
        dir
            .listFiles()
            .orEmpty()
            .mapNotNull { Regex("history-([A-Za-z0-9-]{1,64})\\.json").matchEntire(it.name)?.groupValues?.get(1) }
            .sorted()

    override suspend fun load(): ProfileList =
        withContext(io) {
            dir.mkdirs()
            if (!listFile.exists()) {
                val target = historyFile(Profiles.DEFAULT_ID)
                if (legacy.exists() && !target.exists() && !legacy.renameTo(target)) {
                    throw IOException("The practice history could not be moved into the first profile")
                }
                rebuild().also(::write)
            } else {
                try {
                    Profiles.decode(listFile.readText())
                } catch (e: IllegalArgumentException) {
                    val aside =
                        generateSequence(0) { it + 1 }
                            .map { File(listFile.path + if (it == 0) ".unreadable" else ".unreadable-$it") }
                            .first { !it.exists() }
                    if (!listFile.renameTo(aside)) throw IOException("The profiles could not be read", e)
                    rebuild().also(::write)
                }
            }
        }

    /**
     * A profile for every history file on disk (the default one first when it has a file), named
     * Player, Player 2…; just the default profile when there are none. A history beyond the
     * profile limit stays on disk.
     */
    private fun rebuild(): ProfileList {
        val files = historyIds()
        if (files.isEmpty() || files == listOf(Profiles.DEFAULT_ID)) return ProfileList(listOf(Profiles.legacyDefault()), null)
        val ids = (files.filter { it == Profiles.DEFAULT_ID } + files.filter { it != Profiles.DEFAULT_ID }).take(Profiles.MAX)
        var list = ProfileList(emptyList(), null)
        for ((i, id) in ids.withIndex()) {
            list =
                if (id == Profiles.DEFAULT_ID) {
                    ProfileList(list.profiles + Profiles.legacyDefault(), null)
                } else {
                    Profiles.add(list, id, if (i == 0) "Player" else "Player ${i + 1}", "smile")
                }
        }
        return list
    }

    private fun write(list: ProfileList) {
        val tmp = File(listFile.path + ".tmp")
        tmp.writeText(Profiles.encode(list))
        if (!tmp.renameTo(listFile) && !(listFile.delete() && tmp.renameTo(listFile))) {
            tmp.delete()
            throw IOException("Could not save the profiles")
        }
    }

    override suspend fun save(list: ProfileList) = withContext(io) { write(list) }

    override fun history(id: String): HistoryStore = FileHistoryStore(historyFile(id), io)

    override fun settings(id: String): PieceSettingsStore = FilePieceSettingsStore(settingsFile(id), io)

    private fun settingsFile(id: String) = File(dir, "settings-${historyFile(id).name.removePrefix("history-")}")

    /** By file: one store per drill file, so a deletion can retire the store a pending save writes through. */
    private val drillStores = mutableMapOf<File, FileDrillStore>()

    private fun drillStore(file: File): DrillStore = synchronized(drillStores) { drillStores.getOrPut(file) { FileDrillStore(file, io) } }

    override fun drills(id: String): DrillStore = drillStore(drillFile("drills", id))

    override fun keyDrills(id: String): DrillStore = drillStore(drillFile("keys", id))

    /** By file, like [drillStores]. */
    private val earStores = mutableMapOf<File, FileEarStore>()

    override fun ears(id: String): EarStore = drillFile("ear", id).let { f -> synchronized(earStores) { earStores.getOrPut(f) { FileEarStore(f, io) } } }

    /** By file, like [drillStores]. */
    private val intervalStores = mutableMapOf<File, FileIntervalStore>()

    override fun intervals(id: String): IntervalStore =
        drillFile("intervals", id).let { f -> synchronized(intervalStores) { intervalStores.getOrPut(f) { FileIntervalStore(f, io) } } }

    /** By folder, like [drillStores]. */
    private val takeStores = mutableMapOf<File, FileTakeStore>()

    private fun takeDir(id: String) = File(dir, "takes-${historyFile(id).name.removePrefix("history-").removeSuffix(".json")}")

    override fun takes(id: String): TakeStore = takeDir(id).let { d -> synchronized(takeStores) { takeStores.getOrPut(d) { FileTakeStore(d, io) } } }

    private fun drillFile(
        prefix: String,
        id: String,
    ) = File(dir, "$prefix-${historyFile(id).name.removePrefix("history-")}")

    override suspend fun deleteHistory(id: String) {
        withContext(io) {
            val f = historyFile(id)
            if (f.exists() && !f.delete()) throw IOException("Could not delete the profile's history")
            // Settings are only conveniences: one left behind is harmless and never read by another profile.
            settingsFile(id).delete()
            // A drill save still on its way for this profile must not write the file again.
            for (file in listOf(drillFile("drills", id), drillFile("keys", id))) {
                val store = synchronized(drillStores) { drillStores.remove(file) }
                if (store == null) {
                    file.delete()
                } else {
                    synchronized(store.lock) {
                        store.retired = true
                        file.delete()
                    }
                }
            }
            val ear = drillFile("ear", id)
            val earStore = synchronized(earStores) { earStores.remove(ear) }
            if (earStore == null) {
                ear.delete()
            } else {
                synchronized(earStore.lock) {
                    earStore.retired = true
                    ear.delete()
                }
            }
            val intervals = drillFile("intervals", id)
            val intervalStore = synchronized(intervalStores) { intervalStores.remove(intervals) }
            if (intervalStore == null) {
                intervals.delete()
            } else {
                synchronized(intervalStore.lock) {
                    intervalStore.retired = true
                    intervals.delete()
                }
            }
            // Likewise a take save on its way.
            val takes = takeDir(id)
            val store = synchronized(takeStores) { takeStores.remove(takes) }
            if (store == null) {
                takes.deleteRecursively()
            } else {
                synchronized(store.lock) {
                    store.retired = true
                    takes.deleteRecursively()
                }
            }
        }
    }
}
