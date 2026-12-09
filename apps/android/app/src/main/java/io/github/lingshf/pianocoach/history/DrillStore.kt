package io.github.lingshf.pianocoach.history

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pianocoach.drill.DrillFile
import pianocoach.drill.DrillRecord
import java.io.File
import java.io.IOException

/** One profile's note reading sets, newest first (AN40, docs/ux.md "Note reading drill"). Local only. */
interface DrillStore {
    /** Empty if none are saved yet. Throws [UnreadableHistoryException] if the saved sets cannot be read. */
    suspend fun load(): List<DrillRecord>

    suspend fun save(sets: List<DrillRecord>)
}

/** Keeps nothing on disk; for tests. */
class MemoryDrillStore(
    var sets: List<DrillRecord> = emptyList(),
) : DrillStore {
    override suspend fun load() = sets

    override suspend fun save(sets: List<DrillRecord>) {
        this.sets = sets
    }
}

/**
 * `drills-<id>.json`, written like the history: a temporary file replaces the old one, and a file
 * that cannot be read is moved aside (`.unreadable…`), never overwritten silently.
 */
class FileDrillStore(
    private val file: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : DrillStore {
    /** Guards the file against a save landing after its profile was deleted. */
    internal val lock = Any()

    /** Set, under [lock], when the profile is deleted: no save writes the file again. */
    internal var retired = false

    override suspend fun load(): List<DrillRecord> =
        withContext(io) {
            if (!file.exists()) return@withContext emptyList()
            try {
                DrillFile.decode(file.readText())
            } catch (e: IllegalArgumentException) {
                val aside =
                    generateSequence(0) { it + 1 }
                        .map { File(file.path + if (it == 0) ".unreadable" else ".unreadable-$it") }
                        .first { !it.exists() }
                if (!file.renameTo(aside)) throw UnreadableHistoryException("The note reading sets could not be read", false, e)
                throw UnreadableHistoryException("The note reading sets could not be read; they were kept as ${aside.name}", true, e)
            }
        }

    override suspend fun save(sets: List<DrillRecord>) =
        withContext(io) {
            synchronized(lock) {
                if (retired) return@withContext
                file.parentFile?.mkdirs()
                val tmp = File(file.path + ".tmp")
                tmp.writeText(DrillFile.encode(sets))
                if (!tmp.renameTo(file) && !(file.delete() && tmp.renameTo(file))) {
                    tmp.delete()
                    throw IOException("Could not save the note reading set")
                }
            }
        }
}
