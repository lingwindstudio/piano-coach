package io.github.lingshf.pianocoach.history

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pianocoach.take.Take
import pianocoach.take.TakeFile
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** One profile's takes, by piece, newest first (AN42, docs/ux.md "Record and compare"). Local only. */
interface TakeStore {
    /** Empty if none are saved yet. Throws [UnreadableHistoryException] if the saved takes cannot be read. */
    suspend fun load(scoreId: String): List<Take>

    suspend fun save(
        scoreId: String,
        takes: List<Take>,
    )
}

/** Keeps nothing on disk; for tests. */
class MemoryTakeStore : TakeStore {
    val takes = mutableMapOf<String, List<Take>>()

    /** When set, [load] throws it (a file that cannot be read). */
    var loadFault: Exception? = null

    override suspend fun load(scoreId: String): List<Take> {
        loadFault?.let { throw it }
        return takes[scoreId].orEmpty()
    }

    override suspend fun save(
        scoreId: String,
        takes: List<Take>,
    ) {
        this.takes[scoreId] = takes
    }
}

/**
 * `takes-<id>/<piece>.json`, one file per piece named by a hash of its score id, written like the
 * history: a temporary file replaces the old one, and a file that cannot be read is moved aside
 * (`.unreadable…`), never overwritten silently.
 */
class FileTakeStore(
    private val dir: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : TakeStore {
    /** Guards the folder against a save landing after its profile was deleted. */
    internal val lock = Any()

    /** Set, under [lock], when the profile is deleted: no save writes the folder again. */
    internal var retired = false

    private fun file(scoreId: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(scoreId.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir, hash.take(32) + ".json")
    }

    override suspend fun load(scoreId: String): List<Take> =
        withContext(io) {
            val file = file(scoreId)
            if (!file.exists()) return@withContext emptyList()
            try {
                TakeFile.decode(file.readText()).filter { it.scoreId == scoreId }
            } catch (e: IllegalArgumentException) {
                val aside =
                    generateSequence(0) { it + 1 }
                        .map { File(file.path + if (it == 0) ".unreadable" else ".unreadable-$it") }
                        .first { !it.exists() }
                if (!file.renameTo(aside)) throw UnreadableHistoryException("Your takes could not be read", false, e)
                throw UnreadableHistoryException("Your takes could not be read; they were kept as ${aside.name}", true, e)
            }
        }

    override suspend fun save(
        scoreId: String,
        takes: List<Take>,
    ) = withContext(io) {
        synchronized(lock) {
            if (retired) return@withContext
            val file = file(scoreId)
            dir.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(TakeFile.encode(takes))
            if (!tmp.renameTo(file) && !(file.delete() && tmp.renameTo(file))) {
                tmp.delete()
                throw IOException("Could not save the take")
            }
        }
    }
}
