package com.salesforce.androidsdk.auth.restore

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import org.json.JSONObject
import org.json.JSONTokener

internal class BoundaryViolation : IllegalArgumentException()

internal object ProbeJson {
    const val RP = "restore.example.com"
    private const val MAX_BLOB = 16384
    private val random = SecureRandom()
    fun token(): String = encode(ByteArray(32).also(random::nextBytes))
    fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private inline fun <T> boundary(block: () -> T): T = try { block() }
        catch (_: Exception) { throw BoundaryViolation() }

    fun decodeBlob(value: String): ByteArray = boundary {
        // Reject oversized encoded input before allocating a decoded buffer.
        require(value.length in 1..21848 && value.matches(Regex("[A-Za-z0-9_-]+={0,2}")))
        val unpaddedLength = value.trimEnd('=').length
        require(unpaddedLength % 4 != 1 && unpaddedLength * 6 / 8 <= MAX_BLOB)
        Base64.getUrlDecoder().decode(value).also { require(it.size <= MAX_BLOB) }
    }

    fun get(): String {
        return JSONObject().put("challenge", token()).put("rpId", RP)
            .put("userVerification", "discouraged")
            .put("extensions", JSONObject().put("largeBlob", JSONObject().put("read", true))).toString()
    }

    fun inspect(bytes: ByteArray): ParsedMetadata = boundary {
        require(bytes.size in 1..MAX_BLOB)
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        val payload = completeObject(text)
        require(payload.length() == 3 && payload.opt("version") is Int && payload.opt("version") == 1)
        require((payload.opt("sourceMarker") as? String)?.matches(Regex("[A-Za-z0-9_-]{43}")) == true)
        require((payload.opt("syntheticMyDomain") as? String)?.matches(
            Regex("https://probe-[a-f0-9]{32}\\.example\\.com")) == true)
        ParsedMetadata(payload.getString("syntheticMyDomain"), payload.getString("sourceMarker"))
    }

    fun parse(text: String): JSONObject = boundary {
        require(text.length <= 131072 && text.toByteArray(Charsets.UTF_8).size <= 131072)
        completeObject(text).also {
            require(it.opt("type") == "public-key")
            credentialHash(it)
        }
    }

    private fun completeObject(text: String): JSONObject {
        // JSONTokener treats a literal NUL as end-of-input, even when more bytes follow it.
        require('\u0000' !in text)
        val tokens = JSONTokener(text)
        return JSONObject(tokens).also {
            while (tokens.more()) require(tokens.next() in " \t\r\n")
        }
    }

    private fun extension(response: JSONObject): JSONObject = boundary {
        response.getJSONObject("clientExtensionResults").getJSONObject("largeBlob")
    }
    fun blob(response: JSONObject): ByteArray = boundary {
        decodeBlob(extension(response).get("blob") as String)
    }
    fun validateCredentialId(id: String): ByteArray = boundary {
        require(id.length in 1..2048 && id.matches(Regex("[A-Za-z0-9_-]+={0,2}")))
        Base64.getUrlDecoder().decode(id).also { require(it.isNotEmpty()) }
    }
    fun credentialHash(response: JSONObject): String = boundary {
        hash(validateCredentialId(response.get("rawId") as String))
    }
    fun requireFlag(response: JSONObject, flag: String): Unit = boundary {
        require(extension(response).opt(flag) == true)
    }
}

// Routing metadata is not proof of identity and must never initiate authentication or networking.
internal class ParsedMetadata(val syntheticMyDomain: String, val sourceMarker: String)
