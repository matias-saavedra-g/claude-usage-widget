package com.usage.claudewidget.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Session bookkeeping for the Claude Code status light. Robolectric for org.json. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentStatusTest {

    private fun update(state: AgentState, session: String = "s1", ts: Long = 1L, host: String = "pc") =
        AgentUpdate(session, host, "repo", state, "", true, ts)

    @Test
    fun parsesHookPayload() {
        val json = """{"v":1,"session":"abc","host":"laptop","project":"repo","state":"waiting","message":"Permission to use Bash","notify":false,"ts":42}"""
        val u = AgentUpdate.parse(json.toByteArray())!!
        assertEquals(AgentUpdate("abc", "laptop", "repo", AgentState.WAITING, "Permission to use Bash", false, 42), u)
    }

    @Test
    fun rejectsOtherPayloads() {
        assertNull(AgentUpdate.parse("hello".toByteArray()))
        assertNull(AgentUpdate.parse("""{"session":"a","state":"bogus"}""".toByteArray()))
        assertNull(AgentUpdate.parse("""{"state":"working"}""".toByteArray()))
        assertNull(AgentUpdate.parse("""{"v":2,"session":"a","state":"working"}""".toByteArray()))
        assertEquals(true, AgentUpdate.isTest("""{"test":"ping"}""".toByteArray()))
    }

    @Test
    fun waitingBeatsWorkingBeatsReady() {
        fun s(id: String, st: AgentState) = AgentRules.apply(null, update(st, id), 0L)!!
        assertEquals(AgentLight.NONE, AgentRules.light(emptyList()))
        assertEquals(AgentLight.READY, AgentRules.light(listOf(s("a", AgentState.DONE), s("b", AgentState.IDLE))))
        assertEquals(AgentLight.WORKING, AgentRules.light(listOf(s("a", AgentState.DONE), s("b", AgentState.WORKING))))
        assertEquals(AgentLight.WAITING, AgentRules.light(listOf(s("a", AgentState.WORKING), s("b", AgentState.WAITING))))
    }

    @Test
    fun keepsTurnStartAcrossPermissionPrompts() {
        val working = AgentRules.apply(null, update(AgentState.WORKING, ts = 1), now = 1_000)!!
        val waiting = AgentRules.apply(working, update(AgentState.WAITING, ts = 2), now = 5_000)!!
        val resumed = AgentRules.apply(waiting, update(AgentState.WORKING, ts = 3), now = 9_000)!!
        assertEquals(1_000, resumed.workingSince)
        val done = AgentRules.apply(resumed, update(AgentState.DONE, ts = 4), now = 30_000)!!
        val next = AgentRules.apply(done, update(AgentState.WORKING, ts = 5), now = 60_000)!!
        assertEquals(60_000, next.workingSince)
    }

    @Test
    fun ignoresOutOfOrderAndDropsEnded() {
        val done = AgentRules.apply(null, update(AgentState.DONE, ts = 10), now = 0)!!
        assertSame(done, AgentRules.apply(done, update(AgentState.WORKING, ts = 9), now = 1))
        assertNull(AgentRules.apply(done, update(AgentState.ENDED, ts = 11), now = 2))
    }

    @Test
    fun expiresQuietSessions() {
        val s = AgentRules.apply(null, update(AgentState.WORKING), now = 0)!!
        assertEquals(1, AgentRules.live(listOf(s), AgentRules.SESSION_TTL_MS - 1).size)
        assertEquals(0, AgentRules.live(listOf(s), AgentRules.SESSION_TTL_MS).size)
    }
}
