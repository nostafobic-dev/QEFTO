package dev.nostafobic.qefto

import dev.nostafobic.qefto.phonecopy.CheckId
import dev.nostafobic.qefto.phonecopy.Mark
import dev.nostafobic.qefto.phonecopy.Stand
import dev.nostafobic.qefto.phonecopy.Step
import dev.nostafobic.qefto.phonecopy.Walk
import dev.nostafobic.qefto.phonecopy.soft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/** 3.0.0-rc2 (N-457): the checkup is one movement: nothing in it jumps, starts over or stands still, and no step ends before its real work has. */
class WalkTest {
    private val all = Step.entries.toList()
    private val over = all.associateWith { s -> if (s.piece != null) Stand(300, 300, if (s == Step.Photos) 0.9f else 1f, Mark.Safe) else Stand(mark = Mark.Safe) }
    private val picture = 1f / 60f

    /** Walks to the end of the light, and says how many seconds it took; [each] after every picture, with the seconds so far. */
    private fun Walk.run(limit: Float = 60f, ready: (Float) -> Boolean = { true }, stands: (Float) -> Map<Step, Stand> = { over }, each: (Float) -> Unit = {}): Float {
        var t = 0f
        while (!answering && t < limit) { move(picture, all, stands(t), ready(t)); t += picture; each(t) }
        return t
    }

    @Test fun theStepsOfAPhone() {
        assertEquals(12, Step.plan(CheckId.entries).size)
        assertEquals("what isn't on the phone has no step", 9, Step.plan(CheckId.entries - setOf(CheckId.WhatsApp, CheckId.Codes, CheckId.Google)).size)
        assertEquals(listOf(5.6f - 0.955f, 5.6f + 0.955f), Step.docked(listOf(Step.Way, Step.Telegram, Step.Proof)).values.map { it.x })
        assertEquals("no tile of the dock over another", 5, Step.docked(all).values.map { it.x }.zipWithNext().count { (a, b) -> b - a > 1.7f } + 1)
    }

    @Test fun tenSecondsToItsEnd() {
        // The real work takes longer than the light: ten seconds, whatever the number of steps.
        fun slow(t: Float) = all.associateWith { s -> if (t < (all.indexOf(s) + 0.2f) * 10f / 12f) Stand(of = if (s.piece != null) 300 else 0) else over.getValue(s) }
        val ten = Walk().run(ready = { it > 9.5f }, stands = ::slow)
        assertEquals(10f, ten, 0.9f)
        val early = Walk().run()
        assertEquals("a little faster where everything is known already", 10f / 1.2f, early, 0.3f)
        val hurried = Walk().apply { hurry(); hurry(); hurry() }.run()
        assertEquals("a tap: a little faster, and more taps change nothing", 10f / 1.45f, hurried, 0.3f)
    }

    /** At sixty pictures a second nothing moves further from one to the next than the eye can follow, also when someone taps and when an answer is late. */
    @Test fun nothingJumpsAndNothingStandsStill() {
        for (case in listOf("plain", "tapped", "late")) {
            val walk = Walk()
            fun late(t: Float) = if (case != "late") over else over + (Step.Telegram to (if (t < 4f) Stand() else over.getValue(Step.Telegram))) + (Step.Photos to Stand((t * 30).toInt().coerceAtMost(300), 300, 0.9f, if (t < 10f) null else Mark.Not))
            var before: Map<String, Float>? = null
            var both = 0; var still = 0; var longest = 0
            val steps = HashMap<String, Float>()
            walk.run(stands = ::late) { t ->
                if (case == "tapped" && t in 3f..3.02f) walk.hurry()
                val now = buildMap {
                    all.forEachIndexed { j, s -> put("lift ${s.name}", walk.up(j)); if (s.piece != null) put("fill ${s.name}", walk.level(j).first); put("words ${s.name}", walk.word(j).first) }
                    walk.light().let { put("x", it.x / 10f); put("y", it.y / 20f) }
                    put("line", walk.round); put("shine", walk.shine)
                }
                before?.let { was ->
                    val moved = now.mapValues { (k, v) -> abs(v - was.getValue(k)) }
                    moved.forEach { (k, v) -> steps.merge(k.substringBefore(' '), v, ::maxOf) }
                    still = if (moved.values.sum() < 0.0005f) still + 1 else 0; longest = maxOf(longest, still)
                }
                before = now
                if (walk.up(all.indexOf(Step.Calls)) > 0.55f && walk.up(all.indexOf(Step.Contacts)) > 0.55f) both++
            }
            assertEquals("$case: calls and contacts never come out together", 0, both)
            assertTrue("$case: $steps", steps.all { (k, v) -> v < if (k == "words") 0.36f else if (k == "shine") 0.15f else 0.11f })
            assertTrue("$case: it stood still for $longest pictures", longest <= 3)
        }
    }

    /** What makes the whole thing true: the mark of a step isn't drawn before its work is over, and a count never runs ahead of it. */
    @Test fun noStepEndsBeforeItsWork() {
        val walk = Walk()
        var counted = 0
        fun real(t: Float): Map<Step, Stand> = buildMap {
            put(Step.Way, over.getValue(Step.Way))
            if (t > 6f) put(Step.Telegram, over.getValue(Step.Telegram))
            // Slow photos: a tenth a second from the eighth second on.
            val n = ((t - 8f) * 30f).toInt().coerceIn(0, 300)
            put(Step.Photos, if (n < 300) Stand(n, 300, n / 300f * 0.9f) else Stand(300, 300, 0.9f, Mark.Not))
            for (s in all) if (s != Step.Telegram && s != Step.Photos && s != Step.Way && t > 7f) put(s, over.getValue(s))
        }
        val took = walk.run(limit = 40f, ready = { it > 19f }, stands = ::real) { t ->
            if (t < 6f) assertTrue("$t: ${walk.u}", walk.u <= 1.5f)
            val j = all.indexOf(Step.Photos)
            val s = real(t).getValue(Step.Photos)
            if (s.mark == null) assertTrue("$t: ${walk.u}", walk.u <= j + 0.8001f)
            if (walk.at == j) { val n = walk.count(j, s); assertTrue(n <= maxOf(1, s.done)); assertTrue("it never counts back", n >= counted); counted = n }
            if (t in 4f..5.9f) assertTrue("it waits, and shows it", walk.breath >= 0f)
            if (t in 5.95f..6f) assertTrue("and says so after a while", walk.waits)
        }
        assertEquals(300, counted); assertTrue("$took", took in 19f..26f)
    }

    /** Without the whole answer the light never comes to its end, however long that takes. */
    @Test fun itNeverEndsWithoutAnAnswer() {
        val walk = Walk(); walk.run(limit = 30f, ready = { false })
        assertFalse(walk.answering); assertTrue(walk.u < 12f)
        walk.run(); assertTrue(walk.answering)
    }

    @Test fun withoutMotionEachStepIsSimplyDone() {
        val walk = Walk(calm = true)
        walk.run { all.indices.forEach { j -> assertEquals(0f, walk.up(j), 0f); assertTrue(walk.inside(j).let { it == 0f || it == 1f }); assertTrue(walk.word(j).first.let { it == 0f || it == 1f }) }; assertEquals(0f, walk.shine, 0f) }
        repeat(4) { walk.move(picture, all, over, true) }
        assertEquals("and the answer is there at once", 1f, walk.v, 0f)
    }

    @Test fun theWayBackOfSoft() { for (i in 0..50) assertEquals(i / 50f, soft(0f, 1f, Walk.unsoft(i / 50f)), 0.001f) }

    /** The light passes over the middle of every tile it checks. */
    @Test fun theLightPassesEveryTile() {
        val walk = Walk(all, over); val places = Step.places(all)
        all.indices.forEach { j -> walk.setForTest(j + 0.5f); assertTrue(hypot(walk.light().x - places[j].x, walk.light().y - places[j].y) < 0.01f) }
    }
}
