package com.thelightphone.lp3Keyboard.spellcheck

import android.util.Log
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SpellCheckerSession.SpellCheckerSessionListener
import android.view.textservice.SpellCheckerSession.SpellCheckerSessionParams
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.coroutines.resume

/**
 * Delegates to the platform's spell checker service: [TextServicesManager] hands out a
 * [SpellCheckerSession], and the row's text goes over as one [TextInfo] via
 * `getSentenceSuggestions`, the one request whose answer carries positions
 * ([SentenceSuggestionsInfo] gives each word's offset and length).
 *
 * Replies pair with requests in send order, per session
 */
class SystemSpellChecker(
    private val locale: Locale,
    private val manager: () -> TextServicesManager?,
) : SpellChecker {
    companion object {
        private const val TAG = "SystemSpellChecker"

        /** how long a row waits for the engine before it's given up on */
        const val TIMEOUT_MS = 2000L

        /** suggestions asked for per word */
        const val SUGGESTIONS_LIMIT = 5
    }

    override val name: String get() = "system"

    private val lock = Any()

    /** one request at a time, so a response always pairs with its request */
    private val mutex = Mutex()

    /** the open session, if any. Every thread touching it and [queue] goes through [lock]: the
     *  checking coroutines, the cancellations and the framework's callback thread */
    private var session: SpellCheckerSession? = null

    /** the open session's reply queue: a session's listener owns its queue, so a reply from a
     *  closed session can never reach a row of the session that replaced it */
    private var queue: ReplyQueue? = null

    /** the framework delivers listener callbacks on its binder thread, this executor chooses where the callback body runs */
    private val directExecutor = Executor { it.run() }

    private var closed = false

    override suspend fun check(text: String): Result<List<Misspelling>> {
        if (text.isBlank()) return Result.success(emptyList())
        val managerResult = runCatching { manager() }
        val tsm = managerResult.getOrNull()
        if (tsm == null) {
            // the real exception when the manager threw, a plain one when it just wasn't there
            val failure = managerResult.exceptionOrNull() ?: IllegalStateException("no text services manager")
            Log.w(TAG, "check failed", failure)
            return Result.failure(failure)
        }
        val result = mutex.withLock {
            withTimeoutOrNull(TIMEOUT_MS) {
                suspendCancellableCoroutine { cont ->
                    val opened = runCatching { openSession(tsm) }
                    val pair = opened.getOrNull()
                    if (pair == null) {
                        val failure = opened.exceptionOrNull() ?: IllegalStateException("no spell checker session")
                        Log.w(TAG, "check failed", failure)
                        cont.resume(Result.failure(failure))
                        return@suspendCancellableCoroutine
                    }
                    val (session, queue) = pair
                    val entry = synchronized(lock) { queue.add(text, cont) }
                    // a cancelled row (scrolled away, retyped, timed out) keeps its entry in the
                    // queue, marked, until the engine's reply for it arrives and is dropped
                    cont.invokeOnCancellation { queue.cancel(entry) }
                    runCatching { session.getSentenceSuggestions(arrayOf(TextInfo(text)), SUGGESTIONS_LIMIT) }
                        .onFailure {
                            // the request never went out, no reply will ever arrive for it
                            Log.w(TAG, "failed to send check", it)
                            queue.cancel(entry)
                            synchronized(lock) { queue.remove(entry) }
                            cont.resume(Result.failure(it))
                        }
                }
            }.also { result ->
                // timed out, flush that session
                if (result == null) {
                    Log.w(TAG, "check timed out after ${TIMEOUT_MS}ms")
                    synchronized(lock) { dropSession() }
                }
            }
        }
        return result ?: Result.failure(IllegalStateException("timed out after ${TIMEOUT_MS}ms"))
    }

    /**
     * closes the open session: rows still waiting on it come back empty, and its late replies
     * land in its old queue, which drops them. The caller holds [lock].
     */
    private fun dropSession() {
        runCatching { session?.close() }
        session = null
        queue?.close()
        queue = null
    }

    /** closes the session for good. called when the editor session ends */
    override fun close() = synchronized(lock) {
        dropSession()
        closed = true
    }

    /**
     * the open session, made if needed, and the reply queue that session's listener owns, or
     *  null when there is none (no enabled service, or the checker is closed)
     */
    private fun openSession(tsm: TextServicesManager): Pair<SpellCheckerSession, ReplyQueue>? {
        synchronized(lock) {
            if (closed) return null
            val open = session
            val openQueue = queue
            if (open != null && openQueue != null && !open.isSessionDisconnected) return open to openQueue
            // none yet, or the engine disconnected it
            val newQueue = ReplyQueue()
            val listener = object : SpellCheckerSessionListener {
                override fun onGetSentenceSuggestions(results: Array<SentenceSuggestionsInfo>) {
                    synchronized(lock) {
                        val head = newQueue.deliver() ?: return
                        head.cont.resume(Result.success(mapMisspellings(head.text, results)))
                    }
                }

                override fun onGetSuggestions(results: Array<SuggestionsInfo>) {
                    // not asked for: getSentenceSuggestions is the request with positions
                }
            }
            val params = SpellCheckerSessionParams.Builder().setLocale(locale).build()
            val created: SpellCheckerSession? = tsm.newSpellCheckerSession(params, directExecutor, listener)
            if (created != null) {
                dropSession()
                session = created
                queue = newQueue
            }
            return created?.let { it to newQueue }
        }
    }
}

/**
 * the misspelled ranges in [text], from the engine's per-word offsets and lengths. The engine
 *  sends its suggestions with the check (up to [SystemSpellChecker.SUGGESTIONS_LIMIT]), so each
 *  misspelling keeps them and [Misspelling.suggestions] answers without another request
 */
internal fun mapMisspellings(text: String, results: Array<SentenceSuggestionsInfo>): List<Misspelling> {
    val found = mutableListOf<Misspelling>()
    for (ssi in results) {
        for (i in 0 until ssi.suggestionsCount) {
            val start = ssi.getOffsetAt(i)
            val length = ssi.getLengthAt(i)
            if (start < 0 || length < 0 || start + length > text.length) continue
            val word = text.substring(start, start + length)
            val info = ssi.getSuggestionsInfoAt(i)
            val suggestions = ArrayList<String>(info.suggestionsCount)
            for (j in 0 until info.suggestionsCount) suggestions += info.getSuggestionAt(j)
            if (wordIsMisspelled(info.suggestionsAttributes, suggestions, word)) found += Misspelling(start, start + length, suggestions)
        }
    }
    return found.sortedBy { it.start }
}

/**
 * true when the engine flags [word] as a typo by its [attributes], or — for engines that don't
 * set flags — when it returned corrections for the word and none of them is the word itself: an
 * empty suggestion list means the engine accepted the word, and a list without the word means the
 * engine thinks it's wrong and offers fixes instead
 */
internal fun wordIsMisspelled(attributes: Int, suggestions: List<String>, word: String): Boolean {
    // if the word is in the dictionary, it's not misspelled, ignore suggestion
    if (attributes and SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY != 0) return false
    // typo - probably actually misspelled
    if (attributes and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO != 0) return true
    // for engines that set no flags, an empty suggestion list means the engine accepted the word, and a
    // list without the word means the engine thinks it's wrong and offers fixes instead
    return suggestions.isNotEmpty() && suggestions.none { it.equals(word, ignoreCase = true) }
}

/**
 * One spell checker session's queue of rows waiting on the engine, in send order. Replies come
 * back in the same order, so the head of the queue is the row the arriving reply belongs to.
 *
 * - a row whose job was cancelled ([cancel]) keeps its entry at the head of the queue, marked,
 *   until the reply owed to it arrives and is dropped by [deliver], so a late reply can never
 *   resume a live row;
 * - a request that never went out leaves the queue immediately ([remove])
 * - [close] hands empty results back to the rows still waiting; marked entries are left alone,
 *   because their continuation is cancelled
 *
 * The queue itself is not synchronized!! [SystemSpellChecker] should guard it with its lock
 */
internal class ReplyQueue {
    class Entry(val text: String, val cont: CancellableContinuation<Result<List<Misspelling>>>) {
        @Volatile
        internal var cancelled = false
    }

    private val entries = ArrayDeque<Entry>()

    fun add(text: String, cont: CancellableContinuation<Result<List<Misspelling>>>): Entry =
        Entry(text, cont).also { entries.addLast(it) }

    fun cancel(entry: Entry) {
        entry.cancelled = true
    }

    fun remove(entry: Entry) {
        entries.remove(entry)
    }

    fun deliver(): Entry? {
        val head = entries.firstOrNull() ?: return null
        entries.removeFirst()
        return head.takeUnless { it.cancelled }
    }

    /** the session is going away, every row still waiting comes back empty */
    fun close() {
        while (entries.isNotEmpty()) {
            val entry = entries.removeFirst()
            // a marked entry's continuation is cancelled (resuming it would be silently ignored)
            // or already resumed by the failed-send path (resuming one twice throws), so marked
            // entries are left alone
            if (!entry.cancelled) entry.cont.resume(Result.success(emptyList()))
        }
    }
}