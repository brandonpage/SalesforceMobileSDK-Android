package com.salesforce.androidsdk.auth.restore

import org.json.JSONArray
import org.json.JSONObject

internal object SyntheticJson {
    fun fixture(): ByteArray = JSONObject().put("version", 1)
        .put("syntheticMyDomain", "https://probe-${ProbeJson.hash(ProbeJson.token().toByteArray()).take(32)}.example.com")
        .put("sourceMarker", ProbeJson.token()).toString().toByteArray(Charsets.UTF_8)

    fun create(): String = JSONObject().put("challenge", ProbeJson.token())
        .put("rp", JSONObject().put("id", ProbeJson.RP).put("name", "Synthetic Restore Probe"))
        .put("user", JSONObject().put("id", ProbeJson.token()).put("name", "synthetic-probe")
            .put("displayName", "Synthetic Probe"))
        .put("pubKeyCredParams", JSONArray().put(JSONObject().put("type", "public-key").put("alg", -7))
            .put(JSONObject().put("type", "public-key").put("alg", -257)))
        .put("attestation", "none")
        .put("extensions", JSONObject().put("largeBlob", JSONObject().put("support", "preferred"))).toString()

    fun write(bytes: ByteArray, credentialId: String): String {
        if (bytes.isEmpty() || bytes.size > 16384) throw BoundaryViolation()
        ProbeJson.validateCredentialId(credentialId)
        return JSONObject(ProbeJson.get()).put("allowCredentials", JSONArray().put(
            JSONObject().put("type", "public-key").put("id", credentialId)))
            .put("extensions", JSONObject().put("largeBlob", JSONObject().put("write", ProbeJson.encode(bytes)))).toString()
    }
}
