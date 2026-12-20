package com.localalbum.analysis

import com.localalbum.data.MediaCheckpoint
import com.localalbum.data.Photo
import com.localalbum.data.ScanConsent
import com.localalbum.safety.ActionKind
import com.localalbum.safety.ActionRequest
import org.junit.Assert.*
import org.junit.Test

class RevisionTest {
    private val saved = MediaCheckpoint(volumes = "external_primary|sd", versions = "v1|v2",
        generations = "60|75", full = true, rules = 2)

    @Test fun changesWithoutVersionResetCanUseCompactDirectory() {
        assertTrue(saved.copy(generations = "60|89").canCompare(saved))
        assertTrue(saved.canCompare(saved))
        assertFalse(saved.canCompare(null))
    }

    @Test fun unsafeCheckpointsNeverEnableIncrementalSync() {
        for (row in listOf(saved.copy(full = false), saved.copy(volumes = "external_primary"),
            saved.copy(versions = "v3|v2"), saved.copy(rules = 1), saved.copy(generations = "0|70"),
            saved.copy(generations = "60|74"), saved.copy(generations = "invalid|80"),
            saved.copy(generations = "60|75|82"))) {
            assertFalse(row.canCompare(saved))
        }
        assertFalse(saved.canCompare(saved.copy(full = false)))
    }

    @Test fun malformedSelectionsAreRefused() {
        fun rejected(uris: List<String>, versions: List<String>) =
            runCatching { ActionRequest(ActionKind.DELETE, uris, versions) }.isFailure
        assertTrue(rejected(emptyList(), emptyList()))
        assertTrue(rejected(listOf("a", "a"), listOf("v1", "v1")))
        assertTrue(rejected(listOf("a"), listOf("")))
        assertTrue(rejected(listOf("a", "b"), listOf("v1")))
        assertTrue(rejected(List(101) { "key$it" }, List(101) { "v$it" }))
        assertFalse(rejected(listOf("a", "b"), listOf("v1", "v1")))
    }
    @Test fun firstInstallAndUpgradesRequireExplicitScope() {
        assertFalse(ScanConsent.permits(ScanConsent.NONE, full = true))
        assertFalse(ScanConsent.permits(ScanConsent.NONE, full = false))
        assertTrue(ScanConsent.permits(ScanConsent.SELECTED, full = false))
        assertFalse(ScanConsent.permits(ScanConsent.SELECTED, full = true))
        assertTrue(ScanConsent.permits(ScanConsent.FULL, full = true))
        assertTrue(ScanConsent.permits(ScanConsent.FULL, full = false))
    }

    @Test fun manualCategorySurvivesRenameOnlyAfterTheSameFileIsVerified() {
        val old = Photo("content://test/1", "old.jpg", "DCIM/", 1, 2, 3, 1024, 480, 320,
            analyzed = true, sha256 = "previous", categoryOverride = "美食")
        val fresh = Photo(old.uri, "new.jpg", "Pictures/", 1, 4, 6, 1024, 480, 320)
        val pending = fresh.pendingRevision(old)
        assertFalse(pending.analyzed)
        assertEquals(listOf(TagRules.PENDING), Collections.displayTags(pending))
        assertTrue(Similarity.groups(listOf(old, pending)).isEmpty())
        assertEquals("美食", pending.verifiedRevision("previous").categoryOverride)
        assertEquals(fresh, pending.verifiedRevision("different"))
        assertSame(fresh, fresh.pendingRevision(old.copy(uri = "content://test/2")))
        assertSame(fresh, fresh.pendingRevision(old.copy(size = 2048)))
        assertSame(fresh, fresh.pendingRevision(null))
    }
}
