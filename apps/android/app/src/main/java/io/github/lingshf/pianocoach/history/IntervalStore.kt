package io.github.lingshf.pianocoach.history

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pianocoach.drill.IntervalFile
import pianocoach.drill.IntervalRecord
import java.io.File
import java.io.IOException

/** One profile's Intervals and chords sets, newest first (AN49, docs/ux.md "Intervals and chords"). Local only. */
interface IntervalStore {
    /** Empty if none are saved yet. Throws [UnreadableHistoryException] if the saved sets cannot be read. */
    suspend fun load(): List<IntervalRecord>

    suspend fun save(sets: List<IntervalRecord>)
}

/** Keeps nothing on disk; for tests. */
class MemoryIntervalStore(
    var sets: List<IntervalRecord> = emptyList(),
) : IntervalStore {
    override suspend fun load() = sets

    override suspend fun save(sets: List<IntervalRecord>) {
        this.sets = sets
    }
}

/** `intervals-<id>.json`, written like [FileDrillStore]: replaced through a temporary file, an unreadable one moved aside. */
class FileIntervalStore(
    private val file: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : IntervalStore {
    /** Guards the file against a save landing after its profile was deleted. */
    internal val lock = Any()

    /** Set, under [lock], when the profile is deleted: no save writes the file again. */
    internal var retired = false

    override suspend fun load(): List<IntervalRecord> =
        withContext(io) {
            if (!file.exists()) return@withContext emptyList()
            try {
                IntervalFile.decode(file.readText())
            } catch (e: IllegalArgumentException) {
                val aside =
                    generateSequence(0) { it + 1 }
                        .map { File(file.path + if (it == 0) ".unreadable" else ".unreadable-$it") }
                        .first { !it.exists() }
                if (!file.renameTo(aside)) throw UnreadableHistoryException("The Intervals and chords sets could not be read", false, e)
                throw UnreadableHistoryException("The Intervals and chords sets could not be read; they were kept as ${aside.name}", true, e)
            }
        }

    override suspend fun save(sets: List<IntervalRecord>) =
        withContext(io) {
            synchronized(lock) {
                if (retired) return@withContext
                file.parentFile?.mkdirs()
                val tmp = File(file.path + ".tmp")
                tmp.writeText(IntervalFile.encode(sets))
                if (!tmp.renameTo(file) && !(file.delete() && tmp.renameTo(file))) {
                    tmp.delete()
                    throw IOException("Could not save the Intervals and chords set")
                }
            }
        }
}
