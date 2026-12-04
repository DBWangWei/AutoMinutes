package com.autominutes

import org.junit.Assert.assertEquals
import org.junit.Test

class CampusMigrationTest {
    private val legacy = Pairing(
        host = "10.4.180.64",
        port = 8765,
        fingerprint = "7059D07A8A8277278962E3D5B39E361137B27314B515C4EAFF13CDA42162E212",
        token = "original-member",
        spaceId = "original-space",
        spaceTitle = "original-title",
        discussionId = "original-discussion"
    )

    @Test fun movesThePinnedConnectionWhilePreservingMembershipAndDeliveryIdentity() {
        val campus = legacy.afterCampusMigration()
        assertEquals(legacy.copy(
            host = "10.120.17.1",
            fingerprint = "fd2a037a2e60cfabd22a51d8668bb8ec8d79fdd92db46dda1e46644ebc7a3308"
        ), campus)
        assertEquals(campus, campus.afterCampusMigration())
    }

    @Test fun leavesUnrelatedConnectionsAndInvitesAlone() {
        val unrelated = listOf(
            legacy.copy(host = "10.4.180.65"),
            legacy.copy(port = 8766),
            legacy.copy(fingerprint = "0".repeat(64)),
            legacy.copy(fingerprint = ""),
            legacy.copy(spaceId = null),
            legacy.copy(token = "")
        )
        unrelated.forEach { assertEquals(it, it.afterCampusMigration()) }
    }
}
