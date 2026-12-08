package io.github.gcbond.openhc.connection.stack

import io.github.gcbond.openhc.core.session.SessionLogic
import io.github.gcbond.openhc.core.session.SessionOutput
import io.github.gcbond.openhc.platform.net.Ntb16
import io.github.gcbond.openhc.platform.net.NtbOutLayout
import io.github.gcbond.openhc.platform.net.NtbPort
import io.github.gcbond.openhc.platform.net.NtbPortStartupRecovery
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UsbSocketRunnerStartupTest {
    @Test fun firstDataDisarmsRecoveryAndDeadlineEvenAfterLaterIdle() = verifyLinkContinues(firstDataRead = 2, expectedRetries = 0)

    @Test fun retriesOnceAndContinuesIfPhoneStartsSending() = verifyLinkContinues(firstDataRead = 7, expectedRetries = 1)

    @Test fun nonLegacyLinkKeepsExistingIdleBehavior() = verifyLinkContinues(null, 0, legacy = false)

    private fun verifyLinkContinues(firstDataRead: Int?, expectedRetries: Int, legacy: Boolean = true) {
        val link = FakePort(startupRecoveryEnabled = legacy, firstDataRead = firstDataRead, blockAt = 27)
        val logs = CopyOnWriteArrayList<String>()
        val runner = runner(link, logs)
        runner.use {
            it.start()
            try {
                assertTrue(link.inRead.await(3, TimeUnit.SECONDS), logs.toString())
                if (firstDataRead != null) assertTrue(logs.any { "累计收到 1 个以太网帧" in it })
                assertEquals(expectedRetries, link.retries.get())
                assertFalse(it.isTerminated)
                assertNull(it.failure)
            } finally {
                it.stop()
                link.resumeRead.countDown()
            }
        }
    }

    @Test fun persistentSilenceStopsOnceAtDeadlineAndRetainsSpecificFailure() {
        val link = FakePort()
        val logs = CopyOnWriteArrayList<String>()
        val runner = runner(link, logs)
        runner.use {
            it.start()
            assertTrue(it.awaitTermination(3_000))
            assertEquals(1, link.retries.get())
            assertEquals(24, link.reads.get())
            assertIs<UsbFirstDataTimeout>(it.failure)
            assertTrue(logs.any { "first_data_timeout elapsed_ms=12000" in it })
        }
    }

    @Test fun stopWhileReadingDoesNotRetryOrReportTimeoutForStopOrDetach() {
        for (resultAfterStop in listOf(0, -1)) {
            val link = FakePort(blockAt = 1, blockedReadResult = resultAfterStop)
            val runner = runner(link, CopyOnWriteArrayList())
            runner.use {
                it.start()
                try {
                    assertTrue(link.inRead.await(3, TimeUnit.SECONDS))
                } finally {
                    it.stop()
                    link.resumeRead.countDown()
                }
            }
            assertEquals(0, link.retries.get())
            assertNull(runner.failure)
            assertFalse(runner.linkLost)
        }
    }

    private fun runner(port: FakePort, logs: MutableList<String>) = UsbSocketRunner(
        IdleSession(), {}, port, byteArrayOf(0xc0.toByte(), 0xa8.toByte(), 66, 150.toByte()),
        UsbSocketRunner.Options(log = { logs.add(it) }).apply { receiveClockMillis = { port.elapsedMillis } },
    )

    private class FakePort(
        override val startupRecoveryEnabled: Boolean = true,
        private val firstDataRead: Int? = null,
        private val blockAt: Int? = null,
        private val blockedReadResult: Int = 0,
    ) : NtbPort, NtbPortStartupRecovery {
        override val receiveSize = 16384
        override val outLayout = NtbOutLayout.DEFAULT
        override val maxOutBlockLength = receiveSize
        override val zlpPacketSize = 512
        val retries = AtomicInteger()
        val reads = AtomicInteger()
        val inRead = CountDownLatch(1)
        val resumeRead = CountDownLatch(1)
        var elapsedMillis = 0L
            private set

        override fun receive(buffer: ByteArray, timeoutMs: Int): Int {
            val index = reads.incrementAndGet()
            if (index == blockAt) {
                inRead.countDown()
                resumeRead.await(5, TimeUnit.SECONDS)
                elapsedMillis += 20_000
                return blockedReadResult
            }
            elapsedMillis += timeoutMs
            if (index != firstDataRead) return 0
            val datagram = ByteArray(60)
            return Ntb16.frame(datagram, 0, datagram.size, outLayout, 0, 0).let { it.copyInto(buffer); it.size }
        }

        override fun send(buffer: ByteArray, length: Int, timeoutMs: Int) = true
        override fun restartBeforeFirstData(): Boolean {
            retries.incrementAndGet()
            return true
        }
    }

    private class IdleSession : SessionLogic {
        override val isEnded = false
        override val nextTickAtMillis: Long? = null
        override fun start(nowMillis: Long) = emptyList<SessionOutput>()
        override fun onListening(id: Int, port: Int, nowMillis: Long) = emptyList<SessionOutput>()
        override fun onAccepted(id: Int, remoteHost: String, nowMillis: Long) = emptyList<SessionOutput>()
        override fun onConnected(id: Int, nowMillis: Long) = emptyList<SessionOutput>()
        override fun onData(id: Int, data: ByteArray, offset: Int, length: Int, nowMillis: Long) = emptyList<SessionOutput>()
        override fun onDatagram(id: Int, data: ByteArray, offset: Int, length: Int, nowMillis: Long) = emptyList<SessionOutput>()
        override fun onClosed(id: Int, nowMillis: Long) = emptyList<SessionOutput>()
        override fun onIoError(id: Int, message: String, nowMillis: Long) = emptyList<SessionOutput>()
        override fun onTick(nowMillis: Long) = emptyList<SessionOutput>()
        override fun stop(nowMillis: Long) = emptyList<SessionOutput>()
    }
}
