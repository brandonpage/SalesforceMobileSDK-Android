package com.salesforce.androidsdk.auth.restore

import org.junit.Assert.*
import org.junit.Test

class DestinationEvidenceTest {
    private val payload = "a".repeat(64)
    private val domain = "b".repeat(64)
    private val credential = "c".repeat(64)
    private fun evidence() = Evidence("run", 1, Status.AUTH_BLOCKED, trigger = Trigger.DESTINATION_TEST,
        payloadSha256 = payload, domainSha256 = domain, credentialSha256 = credential, payloadBytes = 123)

    @Test fun independentlySuppliedHashesAndSizeMustAllMatch() {
        val expected = DestinationExpectation(payload, domain, credential, 123)
        expected.verify(evidence())
        for (wrong in listOf(evidence().copy(payloadSha256 = domain), evidence().copy(domainSha256 = payload),
            evidence().copy(credentialSha256 = payload), evidence().copy(payloadBytes = 124),
            evidence().copy(status = Status.NO_CREDENTIAL), evidence().copy(trigger = Trigger.SOURCE_TEST))) {
            assertThrows(IllegalStateException::class.java) { expected.verify(wrong) }
        }
    }

    @Test fun missingMalformedOrOversizedExpectationsFailBeforeProviderUse() {
        for (bad in listOf(null, "", "abc", "g".repeat(64), "a".repeat(65)))
            assertThrows(IllegalArgumentException::class.java) { DestinationExpectation(bad, domain, credential, 123) }
        for (size in listOf(null, 0, -1, 16385))
            assertThrows(IllegalArgumentException::class.java) { DestinationExpectation(payload, domain, credential, size) }
    }
}
