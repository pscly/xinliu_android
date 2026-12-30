package cc.pscly.onememos.worker

import cc.pscly.onememos.domain.util.MemoTextRelation
import org.junit.Assert.assertEquals
import org.junit.Test

class MemoConflictResolutionTest {
    @Test
    fun sameText_acceptsRemoteWithoutRecoveryCopy() {
        assertEquals(MemoConflictAction.ACCEPT_REMOTE, conflictActionFor(MemoTextRelation.SAME))
    }

    @Test
    fun similarText_keepsLocalRecoveryCopy() {
        assertEquals(MemoConflictAction.KEEP_LOCAL_RECOVERY, conflictActionFor(MemoTextRelation.SIMILAR))
    }

    @Test
    fun differentText_keepsLocalRecoveryCopy() {
        assertEquals(MemoConflictAction.KEEP_LOCAL_RECOVERY, conflictActionFor(MemoTextRelation.DIFFERENT))
    }
}
