package com.example.pathfinder_vpn.config.format

import com.example.pathfinder_vpn.core.model.ProfileSource
import com.fasterxml.jackson.databind.ObjectMapper
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.SpecVersion
import java.io.File
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProvisioningCryptoTest {
    private val example = File("schema/example.vpnconf.json").readText()
    private val password = "correct horse battery staple".toCharArray()

    // The minimum keeps the tests fast; files use DEFAULT_ITERATIONS.
    private fun encrypt(text: String = example) = ProvisioningCrypto.encrypt(text, password, iterations = ProvisioningCrypto.ITERATIONS.first)

    @Test
    fun `round-trips to a file that parses like the original`() {
        val sealed = encrypt()
        assertTrue(ProvisioningCrypto.isEncrypted(sealed))
        assertFalse(ProvisioningCrypto.isEncrypted(example))
        assertFalse("PrivateKey" in sealed)
        val opened = ProvisioningCrypto.decrypt(sealed, password)
        val parse = { text: String -> ProvisioningParser.parse(text, ProfileSource.FILE_IMPORT, Instant.EPOCH).getOrThrow() }
        assertEquals(parse(example).profiles.map { it.profile.id }, parse(opened).profiles.map { it.profile.id })
        assertEquals(Json.parseToJsonElement(example).jsonObject["payload"], Json.parseToJsonElement(opened).jsonObject["payload"])
    }

    @Test
    fun `every file gets its own salt and nonce`() {
        assertNotEquals(encrypt(), encrypt())
    }

    @Test
    fun `a wrong password or a changed file is refused as such`() {
        val sealed = encrypt()
        val wrong = assertThrows(ProvisioningPasswordException::class.java) { ProvisioningCrypto.decrypt(sealed, "nope".toCharArray()) }
        assertTrue(wrong.wrongPassword)
        // Raising the iteration count is caught by the additional data, not only by a slow guess.
        val tampered = sealed.replace("\"iterations\": ${ProvisioningCrypto.ITERATIONS.first}", "\"iterations\": ${ProvisioningCrypto.ITERATIONS.first + 1}")
        assertNotEquals(sealed, tampered)
        assertThrows(ProvisioningPasswordException::class.java) { ProvisioningCrypto.decrypt(tampered, password) }
    }

    @Test
    fun `hostile parameters are refused before any work`() {
        val sealed = Json.parseToJsonElement(encrypt()).jsonObject
        fun with(key: String, value: Int): String {
            val encryption = JsonObject(sealed.getValue("encryption").jsonObject + (key to JsonPrimitive(value)))
            return JsonObject(sealed + ("encryption" to encryption)).toString()
        }
        val error = assertThrows(ProvisioningException::class.java) { ProvisioningCrypto.decrypt(with("iterations", 2_000_000_000), password) }
        assertTrue("iterations" in error.message!!)
        assertThrows(ProvisioningException::class.java) { ProvisioningCrypto.decrypt(example, password) }
        assertThrows(ProvisioningException::class.java) { ProvisioningCrypto.encrypt(encrypt(), password) }
    }

    @Test
    fun `the parser explains that a password is needed`() {
        val error = ProvisioningParser.parse(encrypt(), ProfileSource.FILE_IMPORT, Instant.EPOCH).exceptionOrNull()
        assertTrue(error!!.message!!.contains("encrypted with a password"))
    }

    @Test
    fun `the published schema accepts an encrypted file`() {
        val schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(File("schema/vpn-provisioning.schema.json").readText())
        assertEquals(emptySet<Any>(), schema.validate(ObjectMapper().readTree(encrypt())))
        assertEquals("PBKDF2-SHA256-AES256GCM", Json.parseToJsonElement(encrypt()).jsonObject["encryption"]!!.jsonObject["alg"]!!.jsonPrimitive.content)
    }

    @Test
    fun `an empty password is refused`() {
        assertThrows(IllegalArgumentException::class.java) { ProvisioningCrypto.encrypt(example, CharArray(0)) }
    }
}
