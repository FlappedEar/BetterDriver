package com.flappedear.betterdriver.recorder

import com.flappedear.betterdriver.recorder.fake.FakeGnss
import com.flappedear.betterdriver.recorder.store.SessionStore
import com.flappedear.betterdriver.recorder.video.PhoneVideoAlert
import com.flappedear.betterdriver.recorder.video.PhoneVideoStart
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PhoneVideoStartTest {
    private val due = PhoneVideoStart.FirstFrameMicros
    private val missing = PhoneVideoAlert.STATUS_NO_FRAMES to false

    @Test
    fun silenceWithAndWithoutASelectedCameraAndAfterStickyRestart(@TempDir root: File) {
        assertNull(PhoneVideoStart().status(due))
        val gnss = FakeGnss()
        val store = SessionStore(root)
        val rec = Recorder(store).start(SessionInfo(gnss.startUtcMillis, channels = GnssChannels.ALL))
        val video = PhoneVideoStart().apply { expect() }
        repeat(500) { rec.submit(SampleSet(it * 40_000L, gnss.fix(it.toLong()))) }
        assertNull(PhoneVideoAlert.detail(video.status(due - 1)?.first))
        assertEquals(missing, video.status(due))
        assertEquals(missing, PhoneVideoStart().apply { expect() }.status(due))
        rec.stop("user")
        assertEquals(500, store.read(rec.id).sampleSets.size)
    }

    @Test
    fun aStatusIsNotAFrameAndLateSuccessClearsTheAlert() {
        val video = PhoneVideoStart().apply { expect() }
        video.started("a", due - 1)
        val mode = "1080p · 60" to true
        video.reported = mode
        video.synced("a", 0)
        video.synced("other", 100)
        assertEquals(missing, video.status(due))
        video.synced("a", 500)
        assertEquals(mode, video.status(due + 1))
        video.stopped("a", "file_full", due)
        video.synced("a", 1000)
        video.started("b", due + 5)
        assertEquals(missing, video.status(due * 2))
        video.synced("b", 500)
        assertEquals(mode, video.status(due * 2))
        video.reported = PhoneVideoAlert.STATUS_ERROR to false
        assertEquals(PhoneVideoAlert.STATUS_ERROR to false, video.status(due * 3))
    }
}
