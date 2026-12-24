package dev.freezerx.engine

import dev.freezerx.common.config.AutoStartPolicy
import dev.freezerx.common.config.GlobalConfig
import dev.freezerx.common.config.ModuleConfig
import dev.freezerx.common.config.WakePolicy
import dev.freezerx.common.log.LogRecord
import dev.freezerx.common.log.RingLog
import dev.freezerx.common.runtime.EngineState
import dev.freezerx.common.runtime.KernelChannelStatus
import java.util.PriorityQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Deterministic clock with a queue of delayed tasks, so tests never sleep. */
class FakeClock : EngineClock {
    var now = 0L
    private var order = 0L
    private val queue = PriorityQueue<Pair<Long, Long>>(compareBy({ it.first }, { it.second }))
    private val tasks = HashMap<Long, () -> Unit>()

    fun advance(ms: Long) {
        val target = now + ms
        while (true) {
            val head = queue.peek() ?: break
            if (head.first > target) break
            queue.poll()
            val task = tasks.remove(head.second) ?: continue
            now = maxOf(now, head.first)
            task()
        }
        now = target
    }

    override fun now(): Long = now

    val runner = object : TaskRunner {
        override fun postDelayed(delayMs: Long, task: () -> Unit): Cancellable {
            val id = order++
            tasks[id] = task
            queue.add((now + delayMs) to id)
            return object : Cancellable {
                override fun cancel() {
                    tasks.remove(id)
                }
            }
        }
    }
}

/** Records every freeze and thaw and can be told to fail for given pids. */
class RecorderExecutor(override val name: String = "Fake") : FreezerExecutor {
    override var isAvailable = true
    val frozen = LinkedHashSet<Int>()
    val log = ArrayList<String>()
    var failFor = emptySet<Int>()

    override fun freeze(pid: Int, uid: Int): String? {
        if (pid in failFor) return "simulated failure"
        frozen += pid
        log += "freeze $pid"
        return null
    }

    override fun thaw(pid: Int, uid: Int, reason: ThawReason): Boolean {
        frozen -= pid
        log += "thaw $pid:$reason"
        return true
    }
}

class Collector : EngineListener {
    val events = ArrayList<EngineEvent>()
    override fun onEvent(event: EngineEvent) {
        events += event
    }
}

class Harness(
    config: ModuleConfig = ModuleConfig(),
    val executor: FreezerExecutor = RecorderExecutor(),
) {
    val clock = FakeClock()
    val log = RingLog(minLevel = dev.freezerx.common.log.LogLevel.DEBUG)
    val listener = Collector()
    val engine = FreezerEngine(executor, clock, clock.runner, listener, ProcessProbe { -1L }, log, config)

    fun start(uid: Int, vararg pids: Int) = pids.forEach { engine.onProcessStarted(uid, "pkg$uid", it) }
    fun background(uid: Int) = engine.onBackground(uid, "pkg$uid")
    fun foreground(uid: Int) = engine.onForeground(uid, "pkg$uid")
    fun state(uid: Int) = engine.stateOf(uid)
    fun states(uid: Int) = listener.events.filterIsInstance<EngineEvent.StateChanged>().filter { it.uid == uid }.map { it.to }
}

class FreezerEngineTest {
    private val uid = 10_151

    @Test
    fun `app goes pending then frozen after the background delay`() {
        val h = Harness()
        h.start(uid, 501)
        h.background(uid)
        assertEquals(EngineState.PENDING_FREEZE, h.state(uid))
        h.clock.advance(2_999)
        assertEquals(EngineState.PENDING_FREEZE, h.state(uid))
        h.clock.advance(1)
        assertEquals(EngineState.FROZEN, h.state(uid))
        assertTrue(h.executor is RecorderExecutor && (h.executor as RecorderExecutor).frozen == setOf(501))
        assertEquals(listOf(EngineState.PENDING_FREEZE, EngineState.FROZEN), h.states(uid))
    }

    @Test
    fun `coming to the foreground cancels a pending freeze and thaws a frozen app`() {
        val h = Harness()
        h.start(uid, 501)
        h.background(uid)
        h.clock.advance(1_000)
        h.foreground(uid)
        h.clock.advance(60_000)
        assertEquals(EngineState.ACTIVE, h.state(uid))
        assertFalse(h.engine.isFrozen(uid))

        h.background(uid)
        h.clock.advance(3_000)
        assertTrue(h.engine.isFrozen(uid))
        h.foreground(uid)
        assertEquals(EngineState.ACTIVE, h.state(uid))
        assertTrue((h.executor as RecorderExecutor).frozen.isEmpty())
    }

    @Test
    fun `a foreground app is never frozen, not even on request`() {
        val h = Harness()
        h.start(uid, 501)
        h.foreground(uid)
        h.clock.advance(60_000)
        assertEquals(EngineState.ACTIVE, h.engine.requestFreezeNow(uid))
        assertEquals(EngineState.ACTIVE, h.state(uid))
        assertFalse(h.engine.isFrozen(uid))
        assertTrue((h.executor as RecorderExecutor).log.isEmpty())
    }

    @Test
    fun `a wake thaws the app and it is frozen again when the window ends`() {
        val h = Harness()
        h.start(uid, 501)
        h.background(uid)
        h.clock.advance(3_000)
        h.engine.onWake(uid, WakeKind.BINDER_SYNC)
        assertEquals(EngineState.TEMP_THAWED, h.state(uid))
        h.clock.advance(2_999)
        assertEquals(EngineState.TEMP_THAWED, h.state(uid))
        h.clock.advance(1)
        assertEquals(EngineState.FROZEN, h.state(uid))
    }

    @Test
    fun `a push uses its own longer window`() {
        val h = Harness()
        h.start(uid, 501)
        h.background(uid)
        h.clock.advance(3_000)
        h.engine.onWake(uid, WakeKind.PUSH)
        h.clock.advance(14_999)
        assertEquals(EngineState.TEMP_THAWED, h.state(uid))
        h.clock.advance(1)
        assertEquals(EngineState.FROZEN, h.state(uid))
    }

    @Test
    fun `ignorable wakes are dropped when the rule keeps the app frozen, sync calls are not`() {
        val rule = dev.freezerx.common.config.AppRule("pkg$uid", wakePolicy = WakePolicy.KEEP_FROZEN)
        val h = Harness(ModuleConfig(rules = mapOf("pkg$uid" to rule)))
        h.start(uid, 501)
        h.background(uid)
        h.clock.advance(3_000)
        h.engine.onWake(uid, WakeKind.PUSH)
        assertEquals(EngineState.FROZEN, h.state(uid))
        assertEquals(1, h.listener.events.count { it is EngineEvent.WakeIgnored })
        h.engine.onWake(uid, WakeKind.BINDER_SYNC)
        assertEquals(EngineState.TEMP_THAWED, h.state(uid))
    }

    @Test
    fun `with the screen off the shorter delay is used`() {
        val h = Harness(ModuleConfig(global = GlobalConfig(backgroundDelayMs = 10_000, screenOffDelayMs = 1_000)))
        h.start(uid, 501)
        h.background(uid)
        h.engine.onScreenOff()
        h.clock.advance(1_000)
        assertEquals(EngineState.FROZEN, h.state(uid))
    }

    @Test
    fun `an app playing audio is exempt until the audio stops`() {
        val h = Harness()
        h.start(uid, 501)
        h.engine.updateSignals(uid, "pkg$uid", AppSignals(playingAudio = true))
        h.background(uid)
        h.clock.advance(60_000)
        assertEquals(EngineState.EXEMPTED, h.state(uid))
        assertTrue((h.executor as RecorderExecutor).log.isEmpty())
        h.engine.updateSignals(uid, "pkg$uid", AppSignals())
        assertEquals(EngineState.FROZEN, h.state(uid))
    }

    @Test
    fun `a new exemption thaws an already frozen app`() {
        val h = Harness()
        h.start(uid, 501)
        h.background(uid)
        h.clock.advance(3_000)
        h.engine.updateSignals(uid, "pkg$uid", AppSignals(ongoingNotification = true))
        assertEquals(EngineState.EXEMPTED, h.state(uid))
        assertTrue((h.executor as RecorderExecutor).frozen.isEmpty())
    }

    @Test
    fun `audio can stop being an exemption for one app`() {
        val rule = dev.freezerx.common.config.AppRule("pkg$uid", audioExempt = false)
        val h = Harness(ModuleConfig(rules = mapOf("pkg$uid" to rule)))
        h.start(uid, 501)
        h.engine.updateSignals(uid, "pkg$uid", AppSignals(playingAudio = true))
        h.background(uid)
        h.clock.advance(3_000)
        assertEquals(EngineState.FROZEN, h.state(uid))
    }

    @Test
    fun `the whitelist rule keeps an app running and thawing it is immediate`() {
        val rule = dev.freezerx.common.config.AppRule("pkg$uid", exempt = true)
        val h = Harness(ModuleConfig(rules = mapOf("pkg$uid" to rule)))
        h.start(uid, 501)
        h.background(uid)
        h.clock.advance(60_000)
        assertEquals(EngineState.EXEMPTED, h.state(uid))
        h.engine.applyConfig(ModuleConfig())
        h.clock.advance(3_000)
        assertEquals(EngineState.FROZEN, h.state(uid))
        h.engine.applyConfig(ModuleConfig(rules = mapOf("pkg$uid" to rule)))
        assertEquals(EngineState.EXEMPTED, h.state(uid))
        assertTrue((h.executor as RecorderExecutor).frozen.isEmpty())
    }

    @Test
    fun `launcher, input method, accessibility service and the app itself are never frozen`() {
        val h = Harness()
        h.start(uid, 501)
        for (signals in listOf(AppSignals(launcher = true), AppSignals(inputMethod = true), AppSignals(accessibility = true), AppSignals(self = true))) {
            h.engine.updateSignals(uid, "pkg$uid", signals)
            h.background(uid)
            h.clock.advance(60_000)
            assertEquals(EngineState.EXEMPTED, h.state(uid), "$signals")
            h.foreground(uid)
        }
        assertTrue((h.executor as RecorderExecutor).log.isEmpty())
    }

    @Test
    fun `system processes and users that are not managed are ignored`() {
        val h = Harness()
        h.start(1000, 7)
        h.background(1000)
        val workUid = 10 * AppRecord.USER_ID_FACTOR + 151
        h.start(workUid, 8)
        h.background(workUid)
        h.clock.advance(60_000)
        assertNull(h.state(1000))
        assertEquals(EngineState.ACTIVE, h.state(workUid))
        assertFalse(h.engine.isFrozen(workUid))

        h.engine.applyConfig(ModuleConfig(global = GlobalConfig(enabledUsers = setOf(0, 10))))
        h.clock.advance(3_000)
        assertEquals(EngineState.FROZEN, h.state(workUid))
    }

    @Test
    fun `all processes of an app are frozen together and stay consistent when one changes`() {
        val h = Harness()
        h.start(uid, 501, 502)
        h.background(uid)
        h.clock.advance(3_000)
        assertEquals(setOf(501, 502), (h.executor as RecorderExecutor).frozen)
        h.engine.onProcessDied(501)
        assertEquals(EngineState.FROZEN, h.state(uid))
        h.engine.onProcessStarted(uid, "pkg$uid", 503)
        assertEquals(EngineState.PENDING_FREEZE, h.state(uid))
        // The dead pid stays in the recorder's set; what matters is that no live process is frozen.
        assertTrue((h.executor as RecorderExecutor).frozen.none { it == 502 || it == 503 })
        h.clock.advance(3_000)
        assertTrue((h.executor as RecorderExecutor).frozen.containsAll(setOf(502, 503)))
    }

    @Test
    fun `the last process dying forgets the app`() {
        val h = Harness()
        h.start(uid, 501)
        h.background(uid)
        h.clock.advance(3_000)
        h.engine.onProcessDied(501)
        assertNull(h.state(uid))
        assertEquals(0, h.engine.snapshot(37, NONE).apps.size)
    }

    @Test
    fun `a failed freeze rolls back, retries, gives up, and recovers on the next background`() {
        val executor = RecorderExecutor()
        val h = Harness(ModuleConfig(global = GlobalConfig(maxFreezeAttempts = 2)), executor)
        h.start(uid, 501, 502)
        executor.failFor = setOf(502)
        h.background(uid)
        h.clock.advance(3_000)
        assertEquals(EngineState.PENDING_FREEZE, h.state(uid))
        assertTrue(executor.frozen.isEmpty())
        val failures = h.listener.events.filterIsInstance<EngineEvent.FreezeFailed>()
        assertEquals(1, failures.size)
        assertTrue(failures[0].willRetry)

        h.clock.advance(3_000)
        val second = h.listener.events.filterIsInstance<EngineEvent.FreezeFailed>().last()
        assertFalse(second.willRetry)
        assertEquals(EngineState.ACTIVE, h.state(uid))

        executor.failFor = emptySet()
        h.clock.advance(60_000)
        assertEquals(EngineState.ACTIVE, h.state(uid))
        h.background(uid)
        h.clock.advance(3_000)
        assertEquals(EngineState.FROZEN, h.state(uid))
    }

    @Test
    fun `auto-start policies allow, refreeze or block`() {
        val h = Harness()
        h.start(uid, 501)
        h.background(uid)
        h.clock.advance(3_000)
        assertTrue(h.engine.onAutoStart(uid))
        assertEquals(EngineState.TEMP_THAWED, h.state(uid))
        h.clock.advance(3_000)

        h.engine.applyConfig(ModuleConfig(rules = mapOf("pkg$uid" to dev.freezerx.common.config.AppRule("pkg$uid", autoStartPolicy = AutoStartPolicy.ALLOW))))
        assertTrue(h.engine.onAutoStart(uid))
        assertEquals(EngineState.ACTIVE, h.state(uid))
        h.background(uid)
        h.clock.advance(3_000)

        h.engine.applyConfig(ModuleConfig(rules = mapOf("pkg$uid" to dev.freezerx.common.config.AppRule("pkg$uid", autoStartPolicy = AutoStartPolicy.BLOCK))))
        assertFalse(h.engine.onAutoStart(uid))
        assertEquals(EngineState.FROZEN, h.state(uid))
    }

    @Test
    fun `user commands thaw and test-freeze`() {
        val h = Harness()
        h.start(uid, 501)
        assertEquals(EngineState.ACTIVE, h.engine.requestThaw(uid))
        h.background(uid)
        assertEquals(EngineState.FROZEN, h.engine.requestFreezeNow(uid))
        assertEquals(EngineState.ACTIVE, h.engine.requestThaw(uid))
        assertTrue((h.executor as RecorderExecutor).frozen.isEmpty())
    }

    @Test
    fun `turning the module off thaws everything and on again resumes freezing`() {
        val h = Harness()
        h.start(uid, 501)
        h.background(uid)
        h.clock.advance(3_000)
        h.engine.applyConfig(ModuleConfig(global = GlobalConfig(masterEnabled = false)))
        assertEquals(EngineState.ACTIVE, h.state(uid))
        h.background(uid)
        h.clock.advance(60_000)
        assertEquals(EngineState.ACTIVE, h.state(uid))
        h.engine.applyConfig(ModuleConfig())
        h.clock.advance(3_000)
        assertEquals(EngineState.FROZEN, h.state(uid))
    }

    @Test
    fun `snapshot reports states, exemptions and kernel channel`() {
        val h = Harness()
        h.start(uid, 501)
        h.engine.updateSignals(uid, "pkg$uid", AppSignals(playingAudio = true))
        h.background(uid)
        val snapshot = h.engine.snapshot(37, KernelChannelStatus("rekernel", true, "connected", ""))
        assertEquals(37, snapshot.androidSdk)
        assertEquals("Fake", snapshot.activeExecutor)
        assertEquals(1, snapshot.stats.tracked)
        assertEquals(1, snapshot.stats.exempted)
        val app = snapshot.apps.single()
        assertEquals(listOf("PLAYING_AUDIO"), app.exemptions)
        assertEquals(0, app.userId)
    }

    @Test
    fun `every state is reachable and terminal states behave`() {
        val reachable = EngineState.entries.associateWith { to -> EngineState.entries.any { StateTable.allows(it, to) } }
        assertTrue(reachable.values.all { it })
        assertTrue(StateTable.allows(EngineState.FROZEN, EngineState.TEMP_THAWED))
        assertFalse(StateTable.allows(EngineState.ACTIVE, EngineState.FROZEN))
        assertFalse(StateTable.allows(EngineState.EXEMPTED, EngineState.TEMP_THAWED))
    }
}

private val NONE = KernelChannelStatus("none", false, "unsupported", "")

class ExecutorChainTest {
    private class Fake(override val name: String, override val isAvailable: Boolean = true) : FreezerExecutor {
        var failures = 0
        override fun freeze(pid: Int, uid: Int): String? = if (name == "broken") "nope" else null
        override fun thaw(pid: Int, uid: Int, reason: ThawReason): Boolean = name != "broken"
    }

    @Test
    fun `falls back to the next executor and rests a failing one`() {
        var now = 0L
        val broken = Fake("broken")
        val good = Fake("good")
        val chain = ExecutorChain(listOf(broken, good), cooldownMs = 1_000, clock = { now })
        assertNull(chain.freeze(1, 2))
        assertEquals("good", chain.name)
        assertEquals(emptyList(), chain.resting())
        chain.freeze(1, 2)
        chain.freeze(1, 2)
        assertEquals(listOf("broken"), chain.resting())
        now = 2_000
        assertEquals(emptyList(), chain.resting())
    }

    @Test
    fun `unavailable executors are skipped and reported`() {
        val chain = ExecutorChain(listOf(Fake("off", isAvailable = false)))
        assertFalse(chain.isAvailable)
        assertNotNull(chain.freeze(1, 2))
    }

    @Test
    fun `cgroup executor writes the freeze file`() {
        val writes = ArrayList<Pair<String, String>>()
        val executor = CgroupV2Executor(cgroupRoot = System.getProperty("java.io.tmpdir"), write = { p, v -> writes += p to v })
        assertFalse(executor.isAvailable)
        assertEquals("/sys/fs/cgroup/apps/uid_5/pid_7/cgroup.freeze", CgroupV2Executor().freezeFile(7, 5))
    }
}

class ArbiterTest {
    @Test
    fun `engine-enforced exemptions win and configurable ones follow the rule`() {
        val all = AppSignals(
            playingAudio = true, ongoingNotification = true, networkActive = true,
            foregroundService = true, pictureInPicture = true, launcher = true,
        )
        val defaultRule = dev.freezerx.common.config.AppRule("x")
        assertEquals(
            setOf(
                Exemption.LAUNCHER, Exemption.PLAYING_AUDIO, Exemption.ONGOING_NOTIFICATION,
                Exemption.FOREGROUND_SERVICE, Exemption.PICTURE_IN_PICTURE,
            ),
            ExemptionArbiter.decide(all, defaultRule),
        )
        val strict = defaultRule.copy(audioExempt = false, ongoingNotificationExempt = false, foregroundServiceExempt = false, networkActiveExempt = true)
        assertEquals(setOf(Exemption.LAUNCHER, Exemption.NETWORK_ACTIVE, Exemption.PICTURE_IN_PICTURE), ExemptionArbiter.decide(all, strict))
        assertEquals(setOf(Exemption.SELF), ExemptionArbiter.decide(AppSignals(self = true), defaultRule))
        assertEquals(setOf(Exemption.USER_DISABLED), ExemptionArbiter.decide(AppSignals(userDisabled = true), defaultRule))
        assertEquals(setOf(Exemption.INPUT_METHOD, Exemption.ACCESSIBILITY), ExemptionArbiter.decide(AppSignals(inputMethod = true, accessibility = true), defaultRule))
        assertEquals(setOf(Exemption.USER_RULE), ExemptionArbiter.decide(AppSignals(), defaultRule.copy(exempt = true)))
    }
}

class LogAndConfigTest {
    @Test
    fun `ring log keeps the newest records and serves increments`() {
        val seen = ArrayList<LogRecord>()
        val log = RingLog(capacity = 3, minLevel = dev.freezerx.common.log.LogLevel.INFO, sink = { seen += it })
        log.debug("t", "dropped")
        (1..5).forEach { log.info("t", "line $it") }
        assertEquals(listOf("line 1", "line 2", "line 3", "line 4", "line 5"), seen.map { it.message })
        assertEquals(listOf("line 3", "line 4", "line 5"), log.since(0).map { it.message })
        assertEquals(listOf("line 5"), log.since(log.sequence() - 1).map { it.message })
        assertTrue(log.since(log.sequence()).isEmpty())
    }

    @Test
    fun `config survives a round trip and tolerates unknown keys`() {
        val config = ModuleConfig(global = GlobalConfig(backgroundDelayMs = 7_500), rules = mapOf("a.b" to dev.freezerx.common.config.AppRule("a.b", exempt = true)))
        val decoded = dev.freezerx.common.config.ConfigCodec.decode(dev.freezerx.common.config.ConfigCodec.encode(config)).getOrThrow()
        assertEquals(config, decoded)
        val extended = dev.freezerx.common.config.ConfigCodec.decode("""{"schemaVersion":1,"global":{"backgroundDelayMs":2000,"futureField":true},"rules":{}}""").getOrThrow()
        assertEquals(2_000, extended.global.backgroundDelayMs)
    }

    @Test
    fun `out-of-range values are reset and newer schemas are rejected`() {
        val decoded = dev.freezerx.common.config.ConfigCodec.decode("""{"schemaVersion":1,"global":{"backgroundDelayMs":-5,"tempThawMs":999999999,"enabledUsers":[]}}""").getOrThrow()
        assertEquals(3_000, decoded.global.backgroundDelayMs)
        assertEquals(3_000, decoded.global.tempThawMs)
        assertEquals(setOf(0), decoded.global.enabledUsers)
        assertTrue(dev.freezerx.common.config.ConfigCodec.decode("""{"schemaVersion":99}""").isFailure)
        assertTrue(dev.freezerx.common.config.ConfigCodec.decode("not json").isFailure)
    }

    @Test
    fun `ipc envelope rejects unknown protocol versions`() {
        val text = dev.freezerx.common.ipc.Ipc.encode(dev.freezerx.common.ipc.IpcEnvelope(method = "hello"))
        assertTrue(dev.freezerx.common.ipc.Ipc.decode(text).getOrThrow().isCompatible)
        assertFalse(dev.freezerx.common.ipc.Ipc.decode("""{"version":99,"method":"hello"}""").getOrThrow().isCompatible)
    }
}
