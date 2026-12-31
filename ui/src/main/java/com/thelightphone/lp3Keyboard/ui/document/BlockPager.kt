package com.thelightphone.lp3Keyboard.ui.document


import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Moves one editor session's [document] between memory and disk: loads gaps as they come near
 * the screen, from the caller's file ([source]) or [scratch], and pages blocks far from the
 * screen out, edited ones to [scratch]. Reads and appends run on [io], results are applied
 * to the document on [main].
 *
 * The pager uses the files but doesn't own them. Saving still reads after the session
 * ends, so whoever opened them must close them.
 */
class BlockPager(
    private val document: BlockDocument,
    scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val main: CoroutineDispatcher,
    private val scratch: ScratchFile,
) {
    /**
     * the caller's file, once it's open: it can arrive after the session starts (until then
     *  the document is the caller's starting text, and only [scratch] is read)
     */
    var source: TextSource? = null

    /** parent of every load and scratch write; a child of the scope's job, so the scope ending ends it too */
    private val job = Job(scope.coroutineContext[Job])

    private val scope = CoroutineScope(scope.coroutineContext + job)

    /** gaps a load is in flight for, so the same gap is never requested twice. Main only */
    private val inFlight = mutableSetOf<DocKey.Gap>()

    /**
     * loads the end (fromEnd) or the start of [gap] on [io] and applies it on [main]. Skipped
     * while a load for the same gap is in flight, and when the gap is gone (loaded or merged
     * since it was on screen).
     */
    fun load(gap: DocKey.Gap, fromEnd: Boolean) {
        if (!inFlight.add(gap)) return
        val request = document.loadRequest(gap, fromEnd)
        if (request == null) {
            inFlight.remove(gap)
            return
        }
        scope.launch(io) {
            val bytes = read(request)
            withContext(main) {
                inFlight.remove(gap)
                if (bytes != null) document.applyLoad(request, bytes)
            }
        }
    }

    /**
     * reads [gap]'s bytes and applies them before returning, waiting at most [timeoutMs]
     * returns false if it timed out, the read failed or the gap is gone.
     * Blocks the calling thread only for the session's first block,
     * so it's on screen from the first frame instead of popping in.
     */
    fun loadNow(gap: DocKey.Gap, fromEnd: Boolean, timeoutMs: Long): Boolean {
        val request = document.loadRequest(gap, fromEnd) ?: return false
        val bytes = runBlocking {
            withTimeoutOrNull(timeoutMs) { scope.async(io) { read(request) }.await() }
        } ?: return false
        return document.applyLoad(request, bytes)
    }

    /**
     * drops the blocks more than [distance] entries from every item in [visible] (the list items
     * on screen). Unedited ones become gaps at once, edited ones are appended to [scratch] on
     * [io], then become scratch gaps.
     */
    fun dropFar(visible: Set<DocKey>, distance: Int = 3) {
        for (write in document.dropFarBlocks(visible, distance)) {
            scope.launch(io) {
                val start = runCatching { scratch.append(write.bytes) }.getOrNull() ?: return@launch
                withContext(main) { document.applyScratchWrite(write, start) }
            }
        }
    }

    /** cancels every load and scratch write; nothing in flight is applied after this */
    fun close() {
        job.cancel()
        inFlight.clear()
    }

    /** the bytes a load request asks for, or null if the read failed */
    private fun read(request: BlockDocument.LoadRequest): ByteArray? = runCatching {
        when (request.store) {
            Store.Source -> source?.read(request.readStart, request.readEnd)
            Store.Scratch -> scratch.read(request.readStart, request.readEnd)
        }
    }.getOrNull()
}
