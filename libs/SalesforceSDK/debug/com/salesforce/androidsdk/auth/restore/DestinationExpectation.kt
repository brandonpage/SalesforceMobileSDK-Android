package com.salesforce.androidsdk.auth.restore

internal class DestinationExpectation(
    private val payload: String?, private val domain: String?, private val credential: String?, private val size: Int?,
) {
    init {
        require(listOf(payload, domain, credential).all { it?.matches(Regex("[a-f0-9]{64}")) == true })
        require(size != null && size in 1..16384)
    }

    fun verify(evidence: Evidence) {
        check(evidence.status == Status.AUTH_BLOCKED)
        check(evidence.trigger in listOf(Trigger.DESTINATION_TEST, Trigger.FOREGROUND, Trigger.BACKUP))
        check(evidence.payloadSha256 == payload && evidence.domainSha256 == domain &&
            evidence.credentialSha256 == credential && evidence.payloadBytes == size) {
            "Recovered credential metadata does not match independently supplied source evidence"
        }
    }
}
