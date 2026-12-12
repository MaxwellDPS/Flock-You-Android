package com.flockyou.service

import com.flockyou.service.EphemeralSyncAssembler.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Transfer of the in-memory detection list in bounded chunks: planning on the sending side,
 * assembly on the receiving side. Invented rows only.
 */
class EphemeralSyncTest {

    private data class Row(val id: String, val value: String)

    private fun encode(row: Row) = "${row.id}=${row.value}"
    private fun decode(text: String) = Row(text.substringBefore('='), text.substringAfter('='))

    private fun planner(epoch: Long = 7L, maxChunkChars: Int = 40) =
        EphemeralSyncPlanner<Row>(epoch, { it.id }, { it.hashCode().toLong() }, ::encode, maxChunkChars)

    private fun assembler() = EphemeralSyncAssembler<Row> { it.id }

    private fun rows(n: Int, value: String = "v") = (n downTo 1).map { Row("id-%03d".format(it), value) }

    /** Deliver [chunks] and return the result of the last one. */
    private fun EphemeralSyncAssembler<Row>.deliver(chunks: List<EphemeralSync.Chunk<String>>): Result<Row> {
        var last: Result<Row> = Result.Ignored
        for (chunk in chunks) last = accept(chunk.mapRows(::decode))
        return last
    }

    // ---- snapshot ----

    @Test
    fun `a list far over the old 250 row cap arrives whole and in order`() {
        val list = rows(900)
        val chunks = planner().plan(list)!!
        assertTrue("split over several messages", chunks.size > 100)
        val result = assembler().deliver(chunks)
        assertEquals(Result.Applied(list, 0), result)
    }

    @Test
    fun `every chunk stays inside the size bound`() {
        val max = 200
        val chunks = planner(maxChunkChars = max).plan(rows(500, value = "x".repeat(30)))!!
        for (chunk in chunks) {
            val chars = chunk.rows.sumOf { it.length + 1 } + chunk.removedIds.sumOf { it.length + 4 }
            assertTrue("chunk of $chars characters", chars <= max)
        }
    }

    @Test
    fun `a row longer than a chunk travels alone and nothing else is delayed by it`() {
        val list = listOf(Row("a", "1"), Row("big", "y".repeat(500)), Row("c", "3"))
        val chunks = planner(maxChunkChars = 50).plan(list)!!
        assertEquals(listOf(1, 1, 1), chunks.map { it.rows.size })
        assertEquals(Result.Applied(list, 0), assembler().deliver(chunks))
    }

    @Test
    fun `an empty list is one empty snapshot and clears the receiver`() {
        val p = planner()
        val a = assembler()
        a.deliver(p.plan(rows(5))!!)
        val chunks = p.plan(emptyList())!!
        assertEquals(1, chunks.size)
        assertEquals(EphemeralSync.Kind.SNAPSHOT, chunks[0].kind)
        assertEquals(Result.Applied(emptyList<Row>(), 0), a.deliver(chunks))
    }

    @Test
    fun `chunks are held back until the last one arrived`() {
        val list = rows(30)
        val chunks = planner().plan(list)!!
        val a = assembler()
        for (chunk in chunks.dropLast(1)) assertEquals(Result.Incomplete, a.accept(chunk.mapRows(::decode)))
        assertEquals(Result.Applied(list, 0), a.accept(chunks.last().mapRows(::decode)))
    }

    // ---- deltas ----

    @Test
    fun `an unchanged list sends nothing unless forced, and then one small message`() {
        val p = planner()
        val a = assembler()
        val list = rows(50)
        a.deliver(p.plan(list)!!)
        assertNull(p.plan(list))
        val heartbeat = p.plan(list, force = true)!!
        assertEquals(1, heartbeat.size)
        assertTrue(heartbeat[0].rows.isEmpty())
        assertEquals(Result.Applied(list, 0), a.deliver(heartbeat))
    }

    @Test
    fun `a change sends only the changed rows`() {
        val p = planner()
        val a = assembler()
        val list = rows(300)
        a.deliver(p.plan(list)!!)

        // One re-sighting, one new row in front, one row deleted
        val changed = list.toMutableList()
        changed[120] = changed[120].copy(value = "seen-again")
        changed.removeAt(200)
        changed.add(0, Row("id-new", "v"))
        val delta = p.plan(changed)!!
        assertEquals(EphemeralSync.Kind.DELTA, delta[0].kind)
        assertEquals(2, delta.sumOf { it.rows.size })
        assertEquals(1, delta.sumOf { it.removedIds.size })
        assertEquals(Result.Applied(changed, 0), a.deliver(delta))
    }

    @Test
    fun `several new rows keep the sender's order`() {
        val p = planner()
        val a = assembler()
        val list = rows(10)
        a.deliver(p.plan(list)!!)
        val grown = listOf(Row("n3", "v"), Row("n2", "v"), Row("n1", "v")) + list
        assertEquals(Result.Applied(grown, 0), a.deliver(p.plan(grown)!!))
    }

    @Test
    fun `a reordered list or a row inserted in the middle is sent as a snapshot`() {
        val p = planner()
        val a = assembler()
        val list = rows(10)
        a.deliver(p.plan(list)!!)

        val reordered = list.reversed()
        val first = p.plan(reordered)!!
        assertEquals(EphemeralSync.Kind.SNAPSHOT, first[0].kind)
        assertEquals(Result.Applied(reordered, 0), a.deliver(first))

        val inserted = reordered.toMutableList().apply { add(4, Row("mid", "v")) }
        val second = p.plan(inserted)!!
        assertEquals(EphemeralSync.Kind.SNAPSHOT, second[0].kind)
        assertEquals(Result.Applied(inserted, 0), a.deliver(second))
    }

    @Test
    fun `the count of rows dropped by the store's cap travels with the list`() {
        val p = planner()
        val a = assembler()
        val list = rows(5)
        a.deliver(p.plan(list)!!)
        val after = list.dropLast(2)
        assertEquals(Result.Applied(after, 2), a.deliver(p.plan(after, evicted = 2)!!))
    }

    // ---- damage ----

    @Test
    fun `a lost chunk leaves the list alone and asks for a snapshot once`() {
        val p = planner()
        val a = assembler()
        val list = rows(20)
        a.deliver(p.plan(list)!!)

        val next = rows(60, value = "changed")
        val chunks = p.plan(next)!!.map { it.mapRows(::decode) }
        assertTrue(chunks.size >= 4)
        assertEquals(Result.Incomplete, a.accept(chunks[0]))
        // chunks[1] is lost
        assertTrue(a.accept(chunks[2]) is Result.NeedSnapshot)
        for (chunk in chunks.drop(3)) assertEquals(Result.Ignored, a.accept(chunk))

        // The answer to the request brings everything
        assertEquals(Result.Applied(next, 0), a.deliver(p.plan(next, snapshot = true)!!))
    }

    @Test
    fun `a lost delta is noticed by the next one`() {
        val p = planner()
        val a = assembler()
        val list = rows(20)
        a.deliver(p.plan(list)!!)

        val second = listOf(Row("n1", "v")) + list
        p.plan(second) // never arrives
        val third = listOf(Row("n2", "v")) + second
        assertTrue(a.deliver(p.plan(third)!!) is Result.NeedSnapshot)
        // Also by the forced restatement of the revision when nothing else changes
        assertTrue(a.deliver(p.plan(third, force = true)!!) is Result.NeedSnapshot)
        assertEquals(Result.Applied(third, 0), a.deliver(p.plan(third, snapshot = true)!!))
    }

    @Test
    fun `a client that connects in the middle of a transfer asks for a snapshot`() {
        val p = planner()
        val chunks = p.plan(rows(60))!!.map { it.mapRows(::decode) }
        val late = assembler()
        assertTrue(late.accept(chunks[2]) is Result.NeedSnapshot)
        assertEquals(Result.Ignored, late.accept(chunks[3]))
        assertEquals(Result.Applied(rows(60), 0), late.deliver(p.plan(rows(60), snapshot = true)!!))
    }

    @Test
    fun `a delta without a snapshot before it is refused`() {
        val p = planner()
        val synced = assembler()
        val list = rows(10)
        synced.deliver(p.plan(list)!!)
        val delta = p.plan(listOf(Row("n", "v")) + list)!!
        assertTrue(assembler().deliver(delta) is Result.NeedSnapshot)
    }

    @Test
    fun `a newer transfer replaces an unfinished one and stale chunks are ignored`() {
        val p = planner()
        val a = assembler()
        val firstList = rows(40, value = "first")
        val first = p.plan(firstList)!!.map { it.mapRows(::decode) }
        val secondList = rows(40, value = "second")
        val second = p.plan(secondList, snapshot = true)!!.map { it.mapRows(::decode) }

        // Interleaved: the start of the first, the whole second, then the rest of the first
        assertEquals(Result.Incomplete, a.accept(first[0]))
        assertEquals(Result.Incomplete, a.accept(second[0]))
        assertEquals(Result.Ignored, a.accept(first[1]))
        var last: Result<Row> = Result.Ignored
        for (chunk in second.drop(1)) last = a.accept(chunk)
        assertEquals(Result.Applied(secondList, 0), last)
        for (chunk in first.drop(2)) assertEquals(Result.Ignored, a.accept(chunk))
    }

    @Test
    fun `a restarted sender is not mixed with the list of the old one`() {
        val old = planner(epoch = 1L)
        val a = assembler()
        val list = rows(10)
        a.deliver(old.plan(list)!!)

        val restarted = planner(epoch = 2L)
        val firstOfNew = listOf(Row("x", "v"))
        restarted.plan(firstOfNew) // snapshot of the new instance, not seen here
        val delta = restarted.plan(listOf(Row("y", "v")) + firstOfNew)!!
        assertTrue(a.deliver(delta) is Result.NeedSnapshot)
        val snapshot = restarted.plan(listOf(Row("y", "v")) + firstOfNew, snapshot = true)!!
        assertEquals(Result.Applied(listOf(Row("y", "v")) + firstOfNew, 0), a.deliver(snapshot))
        assertEquals(2L, a.heldEpoch)
    }

    @Test
    fun `after a lost connection only a snapshot is accepted`() {
        val p = planner()
        val a = assembler()
        val list = rows(10)
        a.deliver(p.plan(list)!!)
        a.reset()
        assertNull(a.heldEpoch)
        assertTrue(a.deliver(p.plan(listOf(Row("n", "v")) + list)!!) is Result.NeedSnapshot)
    }

    @Test
    fun `two rows with one id are sent as they are`() {
        val p = planner()
        val a = assembler()
        val list = listOf(Row("a", "1"), Row("a", "2"), Row("b", "3"))
        val chunks = p.plan(list)!!
        assertEquals(EphemeralSync.Kind.SNAPSHOT, chunks[0].kind)
        assertEquals(Result.Applied(list, 0), a.deliver(chunks))
        assertEquals(EphemeralSync.Kind.SNAPSHOT, p.plan(list, force = true)!![0].kind)
    }

    // ---- snapshot requests ----

    @Test
    fun `snapshot requests are spaced`() {
        var now = 10_000L
        val gate = SnapshotRequestGate(minIntervalMs = 3_000L) { now }
        assertTrue(gate.tryAcquire())
        now += 2_999
        assertTrue(!gate.tryAcquire())
        now += 1
        assertTrue(gate.tryAcquire())
        // A clock set back does not block requests
        now -= 60_000
        assertTrue(gate.tryAcquire())
    }
}
