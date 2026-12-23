package com.iamfaizankhalid.mithaq.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAccessPolicyTest {
    @Test
    fun policyRoundTripsApprovedRevokedAndApprovalTimes() {
        val policy = AppAccessPolicy(
            approved = setOf("com.iamfaizankhalid.najwa", "com.example.notes"),
            revoked = setOf("com.example.blocked"),
            approvedAt = mapOf(
                "com.iamfaizankhalid.najwa" to 1_798_000_000_000L,
                "com.example.notes" to 1_798_000_000_111L,
            ),
        )

        val decoded = AppAccessPolicy.fromJson(policy.toJson())

        assertEquals(policy, decoded)
    }

    @Test
    fun revokedAppIsRemovedFromApprovedAndItsTimestampIsIgnored() {
        val json = JSONObject()
            .put("approved", org.json.JSONArray().put("com.example.app"))
            .put("revoked", org.json.JSONArray().put("com.example.app"))
            .put(
                "approvedAt",
                JSONObject().put("com.example.app", 1_798_000_000_000L),
            )

        val policy = AppAccessPolicy.fromJson(json)

        assertTrue(policy.approved.isEmpty())
        assertEquals(setOf("com.example.app"), policy.revoked)
        assertTrue(policy.approvedAt.isEmpty())
        assertEquals(0, policy.toJson().getJSONArray("approved").length())
    }

    @Test
    fun missingSectionDefaultsToEmptyPolicy() {
        val policy = AppAccessPolicy.fromJson(JSONObject())

        assertTrue(policy.approved.isEmpty())
        assertTrue(policy.revoked.isEmpty())
        assertTrue(policy.approvedAt.isEmpty())
    }
}
