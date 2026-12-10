package io.github.lingshf.pianocoach.practice

import io.github.lingshf.pianocoach.history.TakeStore
import io.github.lingshf.pianocoach.history.UnreadableHistoryException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import pianocoach.take.Take
import pianocoach.take.Takes

/** The takes of the shown profile and piece, newest first, and why they could not be read or saved. */
data class TakesState(
    val profileId: String? = null,
    val scoreId: String? = null,
    val takes: List<Take> = emptyList(),
    val error: String? = null,
)

/**
 * Every profile's takes by piece (AN42). A change shows at once and is written in order: each write
 * reads the file if not read yet, applies the changes made so far and saves, all under one lock, so
 * no older write lands over a newer one. Changes made while the file cannot be read are kept here and
 * never written over it; a deleted profile's takes are forgotten and never written again.
 * Call it from one thread (the app's main scope).
 */
class TakeShelf(
    private val scope: CoroutineScope,
    private val storeOf: (profileId: String) -> TakeStore,
) {
    private class Shelf(val store: TakeStore) {
        var saved: List<Take>? = null
        val changes = mutableListOf<(List<Take>) -> List<Take>>()
        var error: String? = null

        val shown: List<Take> get() = changes.fold(saved.orEmpty()) { list, change -> change(list) }
    }

    private val shelves = HashMap<Pair<String, String>, Shelf>()
    private val forgotten = HashSet<String>()
    private var current: Pair<String, String>? = null
    private val writes = Mutex()

    private val _state = MutableStateFlow(TakesState())
    val state: StateFlow<TakesState> = _state.asStateFlow()

    /** Shows [scoreId]'s takes of [profileId], or nothing when either is null. */
    fun show(
        profileId: String?,
        scoreId: String?,
    ) {
        current = if (profileId != null && scoreId != null) profileId to scoreId else null
        val key = current ?: return publish()
        shelf(key)
        publish()
        flush(key)
    }

    /** A recorded take of [profileId]: the newest, trimmed to the kept and the latest ones. */
    fun add(
        profileId: String,
        take: Take,
    ) = change(profileId to take.scoreId) { list -> Takes.retain(listOf(take) + list.filter { it.id != take.id }) }

    /**
     * A performance's take (ux.md "Performance"): kept (★) when the piece's saved takes leave room, else a recent one.
     * The room is counted in the saved list when the change is written, never in a list that could not be read.
     */
    fun addPerformance(
        profileId: String,
        take: Take,
    ) = change(profileId to take.scoreId) { list ->
        val others = list.filter { it.id != take.id }
        Takes.retain(listOf(Takes.asPerformance(take, others)) + others)
    }

    /** Keeps (★) or unkeeps a shown take; false when [Takes.MAX_KEPT] are kept already. */
    fun keep(
        id: String,
        kept: Boolean,
    ): Boolean {
        val key = current ?: return false
        val shown = shelves[key]?.shown.orEmpty()
        if (kept && shown.none { it.id == id && it.kept } && !Takes.canKeep(shown)) {
            shelves[key]?.error = "Up to ${Takes.MAX_KEPT} takes of a piece can be kept. Unkeep one first."
            publish()
            return false
        }
        change(key) { list -> Takes.retain(list.map { if (it.id == id) it.copy(kept = kept) else it }) }
        return true
    }

    fun delete(id: String) {
        val key = current ?: return
        change(key) { list -> list.filter { it.id != id } }
    }

    fun take(id: String): Take? = _state.value.takes.firstOrNull { it.id == id }

    /** A deleted profile: its takes are dropped and nothing of it is written again. */
    fun forget(profileId: String) {
        forgotten += profileId
        shelves.keys.filter { it.first == profileId }.forEach { shelves.remove(it) }
        if (current?.first == profileId) current = null
        publish()
    }

    fun dismissError() {
        current?.let { shelves[it]?.error = null }
        publish()
    }

    private fun shelf(key: Pair<String, String>) = shelves.getOrPut(key) { Shelf(storeOf(key.first)) }

    private fun change(
        key: Pair<String, String>,
        change: (List<Take>) -> List<Take>,
    ) {
        // A take sealed after its profile was deleted is dropped.
        if (key.first in forgotten) return
        shelf(key).changes += change
        publish()
        flush(key)
    }

    private fun flush(key: Pair<String, String>) {
        scope.launch {
            writes.withLock {
                val shelf = shelves[key] ?: return@withLock
                if (shelf.saved == null) {
                    try {
                        shelf.saved = shelf.store.load(key.second)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: UnreadableHistoryException) {
                        shelf.error = e.message
                        // Set aside: the piece starts afresh. Otherwise it is read again next time and never overwritten.
                        if (e.setAside) shelf.saved = emptyList()
                    } catch (e: Exception) {
                        shelf.error = "Your takes could not be read: ${e.message ?: "unknown error"}"
                    }
                }
                val saved = shelf.saved
                val n = shelf.changes.size
                if (saved != null && n > 0 && shelves[key] === shelf) {
                    val next = shelf.changes.take(n).fold(saved) { list, change -> change(list) }
                    try {
                        shelf.store.save(key.second, next)
                        shelf.saved = next
                        repeat(n) { shelf.changes.removeAt(0) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        shelf.error = "Could not save your takes: ${e.message ?: "unknown error"}"
                    }
                }
                publish()
            }
        }
    }

    private fun publish() {
        val key = current
        val shelf = key?.let { shelves[it] }
        _state.value =
            if (key == null || shelf == null) {
                TakesState()
            } else {
                TakesState(key.first, key.second, shelf.shown, shelf.error)
            }
    }
}
