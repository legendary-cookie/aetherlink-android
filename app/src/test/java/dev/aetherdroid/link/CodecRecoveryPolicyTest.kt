package dev.aetherdroid.link

import org.junit.Assert.assertEquals
import org.junit.Test

class CodecRecoveryPolicyTest {
    @Test
    fun escalatesFlushRestartBackoffAndResetsOnDecodedFrame() {
        val policy = CodecRecoveryPolicy(maxAttempts = 6)
        assertEquals(CodecRecoveryPolicy.Action.FLUSH_AND_WAIT_IDR to 0L, policy.onError())
        assertEquals(CodecRecoveryPolicy.Action.FLUSH_AND_WAIT_IDR to 0L, policy.onError())
        assertEquals(CodecRecoveryPolicy.Action.RESTART_DECODER to 0L, policy.onError())
        assertEquals(CodecRecoveryPolicy.Action.RESTART_DECODER to 0L, policy.onError())
        assertEquals(CodecRecoveryPolicy.Action.RECONNECT_BACKOFF to 250L, policy.onError())
        assertEquals(CodecRecoveryPolicy.Action.RECONNECT_BACKOFF to 500L, policy.onError())
        assertEquals(CodecRecoveryPolicy.Action.GIVE_UP to 0L, policy.onError())

        policy.onFrameDecoded()
        assertEquals(CodecRecoveryPolicy.Action.FLUSH_AND_WAIT_IDR to 0L, policy.onError())
    }
}
