package com.thelightphone.lp3Keyboard.spellcheck

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.resume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The pairing contract of [ReplyQueue], tested without any Android types: replies arrive in send
 * order, so the head of the queue is the row the arriving reply belongs to. These are the cases
 * that broke twice before: a late reply after a cancel, a failed send behind a marked entry, and
 * [ReplyQueue.close] with rows still waiting.
 */
class ReplyQueueTest {
    @Test
    fun `replies are handed to the rows in send order`() = runTest {
        val queue = ReplyQueue()
        val entries = ArrayList<ReplyQueue.Entry>()
        val jobs = ArrayList<Deferred<Result<List<Misspelling>>>>()
        for (text in listOf("a", "b", "c")) {
            jobs += async(start = CoroutineStart.UNDISPATCHED) {
                suspendCancellableCoroutine { cont -> entries += queue.add(text, cont) }
            }
        }
        assertSame(entries[0], queue.deliver())
        assertSame(entries[1], queue.deliver())
        assertSame(entries[2], queue.deliver())
        assertNull(queue.deliver())
        // the rows the queue handed out are the ones that come back
        entries.forEach { it.cont.resume(Result.success(emptyList())) }
        jobs.forEach { assertEquals(Result.success(emptyList<Misspelling>()), it.await()) }
    }

    @Test
    fun `a late reply after a cancel is dropped and the live rows keep their order`() = runTest {
        val queue = ReplyQueue()
        val entries = ArrayList<ReplyQueue.Entry>()
        val jobs = ArrayList<Deferred<Result<List<Misspelling>>>>()
        for (text in listOf("a", "b", "c")) {
            jobs += async(start = CoroutineStart.UNDISPATCHED) {
                suspendCancellableCoroutine { cont -> entries += queue.add(text, cont) }
            }
        }
        queue.cancel(entries[0])
        // the reply owed to the cancelled row is swallowed by its marked entry, not handed on
        assertNull(queue.deliver())
        // and the live rows still get theirs, in order
        assertSame(entries[1], queue.deliver())
        assertSame(entries[2], queue.deliver())
        assertNull(queue.deliver())
        jobs.forEach { it.cancel() } // the rows themselves are the checker's business, not the queue's
    }

    @Test
    fun `a failed send behind a marked entry leaves the queue, and close skips what was already resumed`() = runTest {
        val queue = ReplyQueue()
        val entries = ArrayList<ReplyQueue.Entry>()
        val jobs = ArrayList<Deferred<Result<List<Misspelling>>>>()
        for (text in listOf("a", "b")) {
            jobs += async(start = CoroutineStart.UNDISPATCHED) {
                suspendCancellableCoroutine { cont -> entries += queue.add(text, cont) }
            }
        }
        queue.cancel(entries[0])
        // b's request never went out: the real code resumes the row with an empty result and then
        // takes its entry out of the queue, even though a marked entry from a cancelled row sits
        // ahead of it. Mirroring that order here means a broken remove() would leave an
        // already-resumed continuation in the queue for close() to resume a second time
        entries[1].cont.resume(Result.success(emptyList()))
        queue.remove(entries[1])
        // close hands nothing back and leaves the marked entry alone: resuming a continuation
        // twice throws, and resuming a cancelled one does nothing at best
        queue.close()
        jobs.forEach { it.cancel() }
    }

    @Test
    fun `close hands empty results back to the rows still waiting`() = runTest {
        val queue = ReplyQueue()
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            suspendCancellableCoroutine { cont -> queue.add("a", cont) }
        }
        queue.close()
        assertEquals(Result.success(emptyList<Misspelling>()), job.await())
    }
}