package com.runpro.core.ble

import java.util.UUID
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Virtual monotonic time and a GATT that can drop callbacks, fail requests and revive in range. */
class BleReconnectStateMachineTest {
    @Test
    fun `setup serializes discovery and each subscription and logs every transition`() {
        val rig = Rig(listOf(HR, RSC))
        rig.machine.start(0)
        assertEquals(listOf(GattOperation.CONNECT), rig.port.requests.map { it.operation })
        rig.ready()
        assertEquals(
            listOf(
                GattOperation.CONNECT,
                GattOperation.DISCOVER_SERVICES,
                GattOperation.SUBSCRIBE,
                GattOperation.SUBSCRIBE
            ),
            rig.port.requests.map { it.operation }
        )
        assertEquals(listOf(HR, RSC), rig.port.requests.mapNotNull { it.characteristic })
        assertEquals(
            listOf(
                BleConnectionState.CONNECTING,
                BleConnectionState.DISCOVERING_SERVICES,
                BleConnectionState.SUBSCRIBING,
                BleConnectionState.STREAMING
            ),
            rig.log.map { it.to }
        )
        assertTrue(
            rig.log.zipWithNext().all { (a, b) ->
                a.to == b.from && a.atMillis <= b.atMillis
            }
        )
    }

    @Test
    fun `disconnect and GATT 133 close before reconnect and stream within ten seconds`() {
        for (status in listOf(0, 133)) {
            val rig = Rig()
            rig.ready()
            val droppedAt = rig.now
            rig.machine.disconnected(rig.session, status, rig.now)
            assertEquals(BleConnectionState.BACKOFF, rig.machine.state)
            assertEquals("close:${rig.session}", rig.port.calls.last())
            rig.advance(999)
            assertEquals(1, rig.port.requests.count { it.operation == GattOperation.CONNECT })
            rig.advance(1)
            assertTrue(rig.port.requests.last().autoConnect)
            rig.ready()
            assertTrue(rig.now - droppedAt < 10_000)
            assertTrue(rig.log.any { it.reason.contains(status.toString()) })
        }
    }

    @Test
    fun `five seconds without data resubscribes then requires actual notifications`() {
        val rig = Rig()
        rig.ready()
        rig.advance(4_999)
        assertEquals(BleConnectionState.STREAMING, rig.machine.state)
        rig.advance(1)
        assertEquals(BleConnectionState.RESUBSCRIBING, rig.machine.state)
        rig.complete()
        assertEquals(BleConnectionState.RESUBSCRIBING, rig.machine.state)
        rig.machine.notification(rig.session, HR, rig.now)
        assertEquals(BleConnectionState.STREAMING, rig.machine.state)
        assertTrue(rig.port.closed.isEmpty())
    }

    @Test
    fun `successful resubscription without data and failed resubscription both reconnect`() {
        for (status in listOf(0, 133)) {
            val rig = Rig()
            rig.ready()
            val stalledAt = rig.now
            rig.advance(5_000)
            rig.complete(status)
            if (status == 0) rig.advance(1_000)
            assertEquals(BleConnectionState.BACKOFF, rig.machine.state)
            rig.advance(1_000)
            rig.ready()
            assertTrue(rig.now - stalledAt < 10_000)
        }
    }

    @Test
    fun `live streams and battery notifications cannot hide a stalled characteristic`() {
        val rig = Rig(listOf(HR, RSC))
        rig.ready()
        repeat(5) {
            rig.advance(1_000)
            rig.machine.notification(rig.session, HR, rig.now)
            rig.machine.notification(rig.session, GattUuids.BATTERY_LEVEL, rig.now)
        }
        assertEquals(BleConnectionState.RESUBSCRIBING, rig.machine.state)
        rig.complete()
        rig.complete()
        rig.machine.notification(rig.session, HR, rig.now)
        rig.advance(1_000)
        assertEquals(BleConnectionState.BACKOFF, rig.machine.state)
    }

    @Test
    fun `every operation has a deadline including slow service discovery`() {
        for (operation in GattOperation.entries) {
            val rig = Rig()
            rig.machine.start(0)
            while (rig.port.requests.last().operation != operation) rig.complete()
            val late = rig.port.requests.last()
            rig.advance(late.timeoutMillis)
            assertEquals(BleConnectionState.BACKOFF, rig.machine.state)
            assertTrue(rig.log.any { it.reason.contains("timeout") })
            rig.machine.completed(late.id, 0, rig.now)
            assertEquals(BleConnectionState.BACKOFF, rig.machine.state)
            rig.advance(1_000)
            rig.ready()
        }
    }

    @Test
    fun `a Polar H10 discovery of 2_2 s on an encrypted link still streams`() {
        // #120: onSearchComplete arrived 2.03-2.2 s after discoverServices on the watch.
        val rig = Rig()
        rig.machine.start(0)
        rig.complete()
        assertEquals(GattOperation.DISCOVER_SERVICES, rig.port.requests.last().operation)
        rig.advance(2_190)
        rig.ready()
        assertEquals(BleConnectionState.STREAMING, rig.machine.state)
    }

    @Test
    fun `discovery just before deadline succeeds and errors at every stage recover`() {
        val slow = Rig()
        slow.machine.start(0)
        slow.complete()
        slow.advance(slow.port.requests.last().timeoutMillis - 11)
        slow.ready()
        for (operation in GattOperation.entries) {
            val rig = Rig()
            rig.machine.start(0)
            while (rig.port.requests.last().operation != operation) rig.complete()
            rig.complete(133)
            assertEquals(BleConnectionState.BACKOFF, rig.machine.state)
            rig.advance(1_000)
            rig.ready()
        }
    }

    @Test
    fun `retry delays grow to eight seconds and reset only when all streams deliver data`() {
        val rig = Rig()
        rig.machine.start(0)
        for (delay in listOf(1_000L, 2_000L, 4_000L, 8_000L, 8_000L)) {
            rig.complete(133)
            val count = rig.port.requests.size
            rig.advance(delay - 1)
            assertEquals(count, rig.port.requests.size)
            rig.advance(1)
            assertEquals(count + 1, rig.port.requests.size)
        }
        rig.ready()
        rig.machine.notification(rig.session, HR, rig.now)
        rig.machine.disconnected(rig.session, 0, rig.now)
        rig.advance(1_000)
        assertEquals(BleConnectionState.CONNECTING, rig.machine.state)
    }

    @Test
    fun `old and duplicate callbacks cannot advance a new session or reset its watchdog`() {
        val rig = Rig()
        rig.ready()
        val old = rig.port.requests.last()
        rig.machine.disconnected(rig.session, 133, rig.now)
        rig.advance(1_000)
        rig.machine.completed(old.id, 0, rig.now)
        rig.machine.disconnected(old.sessionId, 133, rig.now)
        assertEquals(BleConnectionState.CONNECTING, rig.machine.state)
        rig.ready()
        repeat(5) {
            rig.advance(1_000)
            rig.machine.notification(old.sessionId, HR, rig.now)
        }
        assertEquals(BleConnectionState.RESUBSCRIBING, rig.machine.state)
        val current = rig.port.requests.last()
        rig.complete()
        rig.machine.completed(current.id, 133, rig.now)
        assertEquals(BleConnectionState.RESUBSCRIBING, rig.machine.state)
    }

    @Test
    fun `stop cancels all phases and restart never reuses a GATT session`() {
        for (phase in BleConnectionState.entries.filter { it != BleConnectionState.CLOSING }) {
            val rig = Rig()
            when (phase) {
                BleConnectionState.IDLE -> Unit

                BleConnectionState.CONNECTING -> rig.machine.start(0)

                BleConnectionState.DISCOVERING_SERVICES -> {
                    rig.machine.start(0)
                    rig.complete()
                }

                BleConnectionState.SUBSCRIBING -> {
                    rig.machine.start(0)
                    rig.complete()
                    rig.complete()
                }

                else -> {
                    rig.ready()
                    if (phase == BleConnectionState.RESUBSCRIBING) rig.advance(5_000)
                    if (phase == BleConnectionState.BACKOFF) {
                        rig.machine.disconnected(rig.session, 0, rig.now)
                    }
                }
            }
            val old = rig.port.requests.lastOrNull()
            rig.machine.stop(rig.now)
            rig.machine.stop(rig.now)
            assertEquals(BleConnectionState.IDLE, rig.machine.state)
            val count = rig.port.requests.size
            rig.advance(30_000)
            old?.let { rig.machine.completed(it.id, 0, rig.now) }
            assertEquals(count, rig.port.requests.size)
            rig.ready()
            if (old != null) assertTrue(rig.session > old.sessionId)
        }
    }

    @Test
    fun `port exceptions retry and a failed close prevents overlapping GATT clients`() {
        val rig = Rig()
        rig.port.reject = true
        rig.machine.start(0)
        assertEquals(BleConnectionState.BACKOFF, rig.machine.state)
        rig.port.reject = false
        rig.advance(1_000)
        rig.ready()
        rig.port.failClose = true
        rig.machine.disconnected(rig.session, 133, rig.now)
        assertEquals(BleConnectionState.CLOSING, rig.machine.state)
        val count = rig.port.requests.size
        rig.advance(10_000)
        assertEquals(count, rig.port.requests.size)
        rig.machine.stop(rig.now)
        rig.port.failClose = false
        rig.advance(1_000)
        assertEquals(BleConnectionState.IDLE, rig.machine.state)
        assertFalse(rig.port.closed.isEmpty())
    }

    @Test
    fun `return during capped backoff restores data within ten seconds with slow discovery`() {
        val offsets = listOf(0L, 7_999L) + List(20) { Random(it).nextLong(8_000) }
        for (offset in offsets) {
            val rig = Rig()
            rig.machine.start(0)
            for (delay in listOf(1_000L, 2_000L, 4_000L, 8_000L)) {
                rig.complete(133)
                rig.advance(delay)
            }
            rig.complete(133)
            rig.advance(offset)
            val backInRange = rig.now
            rig.advance(8_000 - offset)
            rig.complete()
            rig.advance(1_200) // Delayed service discovery, still within its deadline.
            rig.ready()
            rig.machine.notification(rig.session, HR, rig.now)
            assertEquals(BleConnectionState.STREAMING, rig.machine.state)
            assertTrue(rig.now - backInRange < 10_000, "offset=$offset")
        }
    }

    @Test
    fun `subscription failure discards queued writes while other devices keep streaming`() {
        val rig = Rig(listOf(HR, RSC, GattUuids.CYCLING_POWER_MEASUREMENT))
        val other = Rig()
        other.ready()
        rig.machine.start(0)
        rig.complete()
        rig.complete()
        rig.complete(133)
        assertEquals(BleConnectionState.BACKOFF, rig.machine.state)
        assertEquals(1, rig.port.requests.count { it.operation == GattOperation.SUBSCRIBE })
        assertEquals(BleConnectionState.STREAMING, other.machine.state)
        rig.advance(1_000)
        rig.ready()
    }

    @Test
    fun `a late completion times out without waiting for tick`() {
        val rig = Rig()
        rig.machine.start(0)
        val request = rig.port.requests.last()
        rig.now += request.timeoutMillis
        rig.machine.completed(request.id, 0, rig.now)
        assertEquals(BleConnectionState.BACKOFF, rig.machine.state)
    }

    @Test
    fun `notifications after resubscription grace cannot conceal timeout between ticks`() {
        val rig = Rig()
        rig.ready()
        rig.advance(5_000)
        rig.complete()
        rig.now += 1_001
        rig.machine.notification(rig.session, HR, rig.now)
        assertEquals(BleConnectionState.BACKOFF, rig.machine.state)
    }

    @Test
    fun `backoff resets only after every required stream has delivered data`() {
        val rig = Rig(listOf(HR, RSC))
        rig.machine.start(0)
        rig.complete(133)
        rig.advance(1_000)
        rig.complete(133)
        rig.advance(2_000)
        rig.ready()
        rig.machine.notification(rig.session, HR, rig.now)
        rig.machine.disconnected(rig.session, 133, rig.now)
        rig.advance(3_999)
        assertEquals(BleConnectionState.BACKOFF, rig.machine.state)
        rig.advance(1)
        rig.ready()
        rig.machine.notification(rig.session, HR, rig.now)
        rig.machine.notification(rig.session, RSC, rig.now)
        rig.machine.disconnected(rig.session, 133, rig.now)
        rig.advance(1_000)
        assertEquals(BleConnectionState.CONNECTING, rig.machine.state)
    }

    @Test
    fun `restored data waits for queued resubscriptions and missing write callbacks reconnect`() {
        val rig = Rig(listOf(HR, RSC))
        rig.ready()
        rig.advance(5_000)
        rig.machine.notification(rig.session, HR, rig.now)
        rig.machine.notification(rig.session, RSC, rig.now)
        rig.complete()
        assertEquals(BleConnectionState.RESUBSCRIBING, rig.machine.state)
        rig.complete()
        assertEquals(BleConnectionState.STREAMING, rig.machine.state)
        rig.advance(5_000)
        rig.advance(1_000)
        assertEquals(BleConnectionState.BACKOFF, rig.machine.state)
    }

    @Test
    fun `a sensor that subscribes but never notifies retries slowly after three silent sessions`() {
        // #242: a Zwift RunPod connected, subscribed and stayed silent 93 times in 50 min, every 8-14 s.
        val rig = Rig(listOf(RSC))
        rig.machine.start(0)
        val delays = mutableListOf<Long>()
        repeat(6) {
            rig.ready()
            rig.advance(5_000)
            assertEquals(BleConnectionState.RESUBSCRIBING, rig.machine.state)
            rig.complete()
            rig.advance(1_000)
            assertEquals(BleConnectionState.BACKOFF, rig.machine.state)
            val delay = rig.backoffDelay()
            delays += delay
            rig.advance(delay)
            assertEquals(BleConnectionState.CONNECTING, rig.machine.state)
        }
        assertEquals(listOf(1_000L, 2_000L, 15_000L, 30_000L, 60_000L, 60_000L), delays)
        assertTrue(rig.log.last { it.to == BleConnectionState.BACKOFF }.reason.contains("silent"))

        // Connect timeouts of a silent sensor keep the slow pace instead of falling back to 8 s.
        rig.complete(133)
        assertEquals(60_000L, rig.backoffDelay())
    }

    @Test
    fun `connect timeouts between silent sessions neither reset nor count as silence`() {
        val rig = Rig(listOf(RSC))
        rig.machine.start(0)
        val delays = mutableListOf<Long>()
        repeat(3) {
            rig.ready()
            rig.advance(5_000)
            rig.complete()
            rig.advance(1_000)
            delays += rig.backoffDelay()
            rig.advance(rig.backoffDelay())
            rig.complete(133)
            delays += rig.backoffDelay()
            rig.advance(rig.backoffDelay())
        }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 15_000L), delays)
    }

    @Test
    fun `one notification ends the slow pace and a later dropout reconnects within ten seconds`() {
        val rig = Rig(listOf(RSC))
        rig.machine.start(0)
        repeat(4) {
            rig.ready()
            rig.advance(5_000)
            rig.complete()
            rig.advance(1_000)
            rig.advance(rig.backoffDelay())
        }
        rig.ready()
        rig.machine.notification(rig.session, RSC, rig.now)
        val droppedAt = rig.now
        rig.machine.disconnected(rig.session, 133, rig.now)
        assertEquals(1_000L, rig.backoffDelay())
        rig.advance(1_000)
        rig.ready()
        rig.machine.notification(rig.session, RSC, rig.now)
        assertTrue(rig.now - droppedAt < 10_000)
    }

    @Test
    fun `a sensor that streamed then stalls twice keeps the fast schedule`() {
        val rig = Rig()
        rig.ready()
        rig.machine.notification(rig.session, HR, rig.now)
        val delays = mutableListOf<Long>()
        repeat(2) {
            rig.advance(5_000)
            rig.complete()
            rig.advance(1_000)
            delays += rig.backoffDelay()
            rig.advance(rig.backoffDelay())
            rig.ready()
        }
        assertEquals(listOf(1_000L, 2_000L), delays)
    }

    @Test
    fun `never seen sensors slow down after three consecutive connect timeouts`() {
        for (lateCallback in listOf(false, true)) {
            val rig = Rig()
            rig.machine.start(0)
            for (delay in listOf(1_000L, 2_000L, 15_000L, 30_000L, 60_000L, 60_000L)) {
                val request = rig.port.requests.last()
                if (lateCallback) {
                    rig.now += request.timeoutMillis
                    rig.machine.completed(request.id, 0, rig.now)
                } else {
                    rig.advance(request.timeoutMillis)
                }
                assertEquals(delay, rig.backoffDelay())
                val count = rig.port.requests.size
                rig.machine.completed(request.id, 0, rig.now) // Stale callback cannot count twice.
                rig.advance(delay - 1)
                assertEquals(count, rig.port.requests.size)
                rig.advance(1)
                assertEquals(count + 1, rig.port.requests.size)
            }
            assertTrue(rig.log.any { "3 consecutive connect timeouts" in it.reason })
        }
    }

    @Test
    fun `a successful connect or explicit failure breaks consecutive connect timeouts`() {
        for (failure in listOf("connect status", "disconnect", "discovery timeout")) {
            val rig = Rig()
            rig.machine.start(0)
            repeat(2) {
                rig.advance(3_000)
                rig.advance(rig.backoffDelay())
            }
            when (failure) {
                "connect status" -> rig.complete(133)

                "disconnect" -> rig.machine.disconnected(rig.session, 133, rig.now)

                else -> {
                    rig.complete()
                    rig.advance(5_000)
                }
            }
            rig.advance(rig.backoffDelay())
            rig.advance(3_000)
            assertEquals(8_000L, rig.backoffDelay(), failure)
            rig.advance(8_000)
            rig.advance(3_000)
            assertEquals(8_000L, rig.backoffDelay(), failure)
            rig.advance(8_000)
            rig.advance(3_000)
            assertEquals(15_000L, rig.backoffDelay(), failure)
        }
    }

    @Test
    fun `first measurement ends slow timeouts and protects later timeouts and silence for R8`() {
        val rig = Rig()
        rig.machine.start(0)
        repeat(5) {
            rig.advance(3_000)
            rig.advance(rig.backoffDelay())
        }
        rig.ready()
        rig.machine.notification(rig.session, HR, rig.now)
        rig.machine.disconnected(rig.session, 133, rig.now)
        assertEquals(1_000L, rig.backoffDelay())
        rig.advance(1_000)
        for (delay in listOf(2_000L, 4_000L, 8_000L, 8_000L, 8_000L, 8_000L)) {
            rig.advance(3_000)
            assertEquals(delay, rig.backoffDelay())
            rig.advance(delay)
        }
        repeat(5) {
            rig.ready()
            rig.advance(5_000)
            rig.complete()
            rig.advance(1_000)
            assertEquals(8_000L, rig.backoffDelay())
            rig.advance(8_000)
        }
        rig.ready()
        rig.machine.notification(rig.session, HR, rig.now)
        assertEquals(BleConnectionState.STREAMING, rig.machine.state)
    }

    @Test
    fun `stop and start reset timeout history and the streamed exemption`() {
        val rig = Rig()
        rig.ready()
        rig.machine.notification(rig.session, HR, rig.now)
        rig.machine.stop(rig.now)
        repeat(2) {
            rig.machine.start(rig.now)
            for (delay in listOf(1_000L, 2_000L, 15_000L)) {
                rig.advance(3_000)
                assertEquals(delay, rig.backoffDelay())
                rig.advance(delay)
            }
            rig.machine.stop(rig.now)
            val count = rig.port.requests.size
            rig.advance(60_000)
            assertEquals(count, rig.port.requests.size)
        }
    }

    @Test
    fun `the next deadline is the in-flight timeout, the silence watchdog or the backoff`() {
        val rig = Rig()
        assertNull(rig.machine.nextDeadlineMillis(), "an idle controller waits for nothing")
        rig.machine.start(0)
        assertEquals(3_000, rig.machine.nextDeadlineMillis(), "connect timeout")
        rig.ready()
        assertEquals(rig.now + 5_000, rig.machine.nextDeadlineMillis(), "silence watchdog")
        rig.now += 700
        rig.machine.notification(rig.session, HR, rig.now)
        assertEquals(rig.now + 5_000, rig.machine.nextDeadlineMillis(), "data moves the watchdog")
        rig.machine.disconnected(rig.session, 8, rig.now)
        assertEquals(rig.now + 1_000, rig.machine.nextDeadlineMillis(), "backoff")
        rig.machine.stop(rig.now)
        assertNull(rig.machine.nextDeadlineMillis())
    }

    @Test
    fun `ticking only at the deadlines gives the same transitions as ticking every 100 ms`() {
        // A sensor that streams once, then goes silent for good: watchdog, resubscribe timeout, close,
        // backoff and connect timeouts, all driven by ticks alone.
        val polled = Rig().apply { ready() }
        val driven = Rig().apply { ready() }
        val end = 120_000L
        while (polled.now < end) polled.advance(100)
        var ticks = 0
        var next = driven.machine.nextDeadlineMillis()
        while (next != null && next <= end) {
            driven.now = maxOf(next, driven.now)
            driven.machine.tick(driven.now)
            ticks++
            check(ticks < 1_000) { "deadline does not advance at ${driven.now}" }
            next = driven.machine.nextDeadlineMillis()
        }

        val expected = polled.log.map { Triple(it.from, it.to, it.reason) }
        assertEquals(expected, driven.log.map { Triple(it.from, it.to, it.reason) })
        polled.log.zip(driven.log).forEach { (a, b) ->
            val lag = a.atMillis - b.atMillis
            assertTrue(lag in 0..99, "polled ${a.atMillis} vs deadline ${b.atMillis}")
        }
        val polledTicks = end / 100
        assertTrue(ticks * 20 < polledTicks, "$ticks deadline ticks against $polledTicks polled")
    }

    private class Rig(characteristics: List<UUID> = listOf(HR)) {
        val port = FakeGatt()
        val log = mutableListOf<BleTransition>()
        val machine = BleConnectionStateMachine(port, characteristics, log::add)
        var now = 0L
        val session get() = port.requests.last().sessionId

        fun advance(millis: Long) {
            now += millis
            machine.tick(now)
        }

        fun complete(status: Int = 0) {
            val request = port.requests.last()
            now += 10
            port.finish(request.id)
            machine.completed(request.id, status, now)
        }

        /** The delay of the backoff just entered, from its logged reason. */
        fun backoffDelay(): Long {
            check(machine.state == BleConnectionState.BACKOFF)
            return log.last().reason.substringAfter("retry in ").substringBefore(" ms").toLong()
        }

        fun ready() {
            if (machine.state == BleConnectionState.IDLE) machine.start(now)
            repeat(10) {
                if (machine.state == BleConnectionState.STREAMING) return
                complete()
            }
            error("Did not reach streaming: ${machine.state}")
        }
    }

    private class FakeGatt : GattPort {
        val requests = mutableListOf<GattRequest>()
        val calls = mutableListOf<String>()
        val closed = mutableListOf<Long>()
        private var pending: Long? = null
        private var liveSession: Long? = null
        var reject = false
        var failClose = false

        override fun execute(request: GattRequest) {
            check(pending == null) { "Overlapping GATT operations" }
            if (request.operation == GattOperation.CONNECT) {
                check(liveSession == null) { "Connect before previous GATT closed" }
                liveSession = request.sessionId
            }
            check(liveSession == request.sessionId)
            pending = request.id
            requests += request
            calls += "${request.operation}:${request.sessionId}"
            check(!reject) { "request rejected" }
        }

        fun finish(requestId: Long) {
            check(pending == requestId)
            pending = null
        }

        override fun close(sessionId: Long) {
            calls += "close:$sessionId"
            check(!failClose) { "close failed" }
            closed += sessionId
            pending = null
            liveSession = null
        }
    }

    private companion object {
        val HR = GattUuids.HEART_RATE_MEASUREMENT
        val RSC = GattUuids.RSC_MEASUREMENT
    }
}
