package io.github.lingshf.pianocoach.history

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pianocoach.drill.EarFile
import pianocoach.drill.EarRecord
import java.io.File
import java.io.IOException

/** One profile's Play it back sets, newest first (AN45, docs/ux.md "Play it back"). Local only. */
interface EarStore {
    /** Empty if none are saved yet. Throws [UnreadableHistoryException] if the saved sets cannot be read. */
    suspend fun load(): List<EarRecord>

    suspend fun save(sets: List<EarRecord>)
}

/** Keeps nothing on disk; for tests. */
class MemoryEarStore(
    var sets: List<EarRecord> = emptyList(),
) : EarStore {
    override suspend fun load() = sets

    override suspend fun save(sets: List<EarRecord>) {
        this.sets = sets
    }
}

/** `ear-<id>.json`, written like [FileDrillStore]: replaced through a temporary file, an unreadable one moved aside. */
class FileEarStore(
    private val file: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : EarStore {
    /** Guards the file against a save landing after its profile was deleted. */
    internal val lock = Any()

    /** Set, under [lock], when the profile is deleted: no save writes the file again. */
    internal var retired = false

    override suspend fun load(): List<EarRecord> =
        withContext(io) {
            if (!file.exists()) return@withContext emptyList()
            try {
                EarFile.decode(file.readText())
            } catch (e: IllegalArgumentException) {
                val aside =
                    generateSequence(0) { it + 1 }
                        .map { File(file.path + if (it == 0) ".unreadable" else ".unreadable-$it") }
                        .first { !it.exists() }
                if (!file.renameTo(aside)) throw UnreadableHistoryException("The Play it back sets could not be read", false, e)
                throw UnreadableHistoryException("The Play it back sets could not be read; they were kept as ${aside.name}", true, e)
            }
        }

    override suspend fun save(sets: List<EarRecord>) =
        withContext(io) {
            synchronized(lock) {
                if (retired) return@withContext
                file.parentFile?.mkdirs()
                val tmp = File(file.path + ".tmp")
                tmp.writeText(EarFile.encode(sets))
                if (!tmp.renameTo(file) && !(file.delete() && tmp.renameTo(file))) {
                    tmp.delete()
                    throw IOException("Could not save the Play it back set")
                }
            }
        }
}
