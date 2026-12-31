package com.thelightphone.lp3Keyboard.spellcheck

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore

// one row the editor shows
// a "row" is a line of text (rows are delimited by newlines)
data class VisibleRow<KeyType>(val key: KeyType, val text: String)

/**
 * Links the editor to a [SpellChecker]: the UI pushes what's on screen (plus a margin) in with
 * [setVisible], and results come out as [misspellings], by row key.
 *
 * [KeyType] is the editor's row key type
 * [skipRules] drop flagged words that aren't really misspelled
 */
class SpellCheckController<KeyType>(
    private val checker: SpellChecker,
    private val scope: CoroutineScope,
    private val skipRules: List<SkipRule> = SkipRules.default,
) {
    private companion object {
        private const val TAG = "SpellCheckController"

        /** how long a row's text must sit still before it's checked, so typing doesn't start one per key */
        const val DEBOUNCE_MS = 200L

        /** how many checks run at once */
        const val MAX_IN_FLIGHT = 3

        /** how many row texts the cache holds */
        const val CACHE_LIMIT = 128
    }

    /** results by row text, least-recently-used first out. Failed checks are never cached */
    private val cache = object : LinkedHashMap<String, List<Misspelling>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Misspelling>>?) =
            size > CACHE_LIMIT
    }

    /** each visible row key to the text its job was scheduled for, and the job */
    private val jobs = mutableMapOf<KeyType, Pair<String, Job>>()

    /** the rows on screen, in check order */
    private var visible: List<VisibleRow<KeyType>> = emptyList()

    private var cursorKey: KeyType? = null

    private val _misspellings = MutableStateFlow<Map<KeyType, Result<List<Misspelling>>>>(emptyMap())

    /** results by row key */
    val misspellings: StateFlow<Map<KeyType, Result<List<Misspelling>>>> = _misspellings.asStateFlow()

    private val inFlight = Semaphore(MAX_IN_FLIGHT)

    fun setVisible(rows: List<VisibleRow<KeyType>>, cursorKey: KeyType? = null) {
        this.cursorKey = cursorKey
        // the cursor's row is checked last, so visible rows that aren't changing finish first
        visible = rows.filter { it.key != cursorKey } + rows.filter { it.key == cursorKey }
        reschedule()
    }

    fun close() {
        for ((_, job) in jobs.values) job.cancel()
        jobs.clear()
        _misspellings.value = emptyMap()
        checker.close()
    }

    /** cancels the jobs of rows that left the screen, schedules the new and changed ones */
    private fun reschedule() {
        val keys = visible.mapTo(HashSet()) { it.key }
        for ((key, pair) in jobs.toMap()) {
            if (key !in keys) {
                jobs.remove(key)
                pair.second.cancel()
                _misspellings.update { it - key }
            }
        }
        for (row in visible) {
            val current = jobs[row.key]
            // already scheduled or in flight
            if (current != null && current.first == row.text) continue
            // the text changed: the old check is wrong now
            current?.second?.cancel()
            _misspellings.update { it - row.key }
            val cached = cache[row.text]
            if (cached != null) {
                jobs.remove(row.key)
                _misspellings.update { it + (row.key to Result.success(cached)) }
                continue
            }
            jobs[row.key] = row.text to scope.launch { checkRow(row) }
        }
    }

    private suspend fun checkRow(row: VisibleRow<KeyType>) {
        // typing re-schedules the row on every change, so the debounce lives here
        delay(DEBOUNCE_MS)
        inFlight.acquire()
        try {
            checker.check(row.text)
                .onSuccess { found ->
                    val kept = found.filterNot { misspelling ->
                        val flagged = FlaggedWord(row.text, misspelling)
                        skipRules.any { it.skip(flagged) }
                    }
                    cache[row.text] = kept
                    _misspellings.update { it + (row.key to Result.success(kept)) }
                }
                // the check failed: nothing to cache, so the row is checked again when it's
                // rescheduled, and the failure is published by key so the UI can react
                .onFailure { failure ->
                    Log.w(TAG, "check failed for row", failure)
                    _misspellings.update { it + (row.key to Result.failure(failure)) }
                }
        } finally {
            inFlight.release()
        }
    }
}