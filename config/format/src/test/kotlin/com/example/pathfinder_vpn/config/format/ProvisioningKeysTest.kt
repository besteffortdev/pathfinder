package com.example.pathfinder_vpn.config.format

import com.example.pathfinder_vpn.core.model.ProfileSource
import com.example.pathfinder_vpn.core.model.SecretRef
import com.fasterxml.jackson.databind.ObjectMapper
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.SpecVersion
import java.io.File
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProvisioningKeysTest {
    private val example = File("schema/example.vpnconf.json").readText()

    // Written by `openssl genpkey -algorithm X25519` and `openssl pkey -pubout` (throwaway).
    private val opensslPrivate = """
        -----BEGIN PRIVATE KEY-----
        MC4CAQAwBQYDK2VuBCIEIGAEU5lUIgmVJqkYkJj1qfgWtd/zlDmeEDsQHjHD6G5m
        -----END PRIVATE KEY-----
    """.trimIndent()
    private val opensslPublic = """
        -----BEGIN PUBLIC KEY-----
        MCowBQYDK2VuAyEAtO6Uov5szi+C5pqTDizvB/200db5ZmPS8SM4k42U6k0=
        -----END PUBLIC KEY-----
    """.trimIndent()

    private fun parse(text: String): ParsedProvisioning {
        var n = 0
        return ProvisioningParser.parse(text, ProfileSource.FILE_IMPORT, Instant.EPOCH) { SecretRef("s${++n}") }.getOrThrow()
    }

    @Test
    fun `round-trips to a file that parses like the original`() {
        val pair = ProvisioningKeys.generate()
        val sealed = ProvisioningKeys.encrypt(example, ProvisioningKeys.publicKey(pair.publicPem)!!)
        assertTrue(ProvisioningKeys.isEncrypted(sealed))
        assertFalse(ProvisioningKeys.isEncrypted(example))
        assertFalse("PRIVATE KEY" in sealed || "wireguard" in sealed)
        val encryption = Json.parseToJsonElement(sealed).jsonObject["encryption"]!!.jsonObject
        assertEquals(pair.kid, encryption["kid"]!!.jsonPrimitive.content)

        val opened = ProvisioningKeys.decrypt(sealed, ProvisioningKeys.privateKeys(pair.privatePem)!!)
        assertEquals(parse(example).profiles.map { it.profile }, parse(opened).profiles.map { it.profile })
    }

    @Test
    fun `reads keys made by openssl and their pairs match`() {
        val private = ProvisioningKeys.privateKeys(opensslPrivate)!!.single()
        val public = ProvisioningKeys.publicKey(opensslPublic)!!
        assertTrue(public.contentEquals(ProvisioningKeys.publicOf(private)))
        val sealed = ProvisioningKeys.encrypt(example, public)
        parse(ProvisioningKeys.decrypt(sealed, listOf(private)))
    }

    @Test
    fun `several keys open a file made for any of them`() {
        val old = ProvisioningKeys.generate()
        val new = ProvisioningKeys.generate()
        val keys = ProvisioningKeys.privateKeys(old.privatePem + "\n" + new.privatePem)!!
        assertEquals(2, keys.size)
        parse(ProvisioningKeys.decrypt(ProvisioningKeys.encrypt(example, ProvisioningKeys.publicKey(new.publicPem)!!), keys))
        parse(ProvisioningKeys.decrypt(ProvisioningKeys.encrypt(example, ProvisioningKeys.publicKey(old.publicPem)!!), keys))
    }

    @Test
    fun `a wrong key, a changed file, a swapped key id or no key fail with a reason`() {
        val pair = ProvisioningKeys.generate()
        val other = ProvisioningKeys.privateKeys(ProvisioningKeys.generate().privatePem)!!
        val mine = ProvisioningKeys.privateKeys(pair.privatePem)!!
        val sealed = ProvisioningKeys.encrypt(example, ProvisioningKeys.publicKey(pair.publicPem)!!)

        val wrong = assertThrows(ProvisioningException::class.java) { ProvisioningKeys.decrypt(sealed, other) }
        assertTrue(pair.kid in wrong.message!!, wrong.message)
        val payload = Json.parseToJsonElement(sealed).jsonObject["payload"]!!.jsonPrimitive.content
        val flipped = payload.replaceRange(10, 11, if (payload[10] == 'A') "B" else "A")
        assertThrows(ProvisioningException::class.java) { ProvisioningKeys.decrypt(sealed.replace(payload, flipped), mine) }
        assertThrows(ProvisioningException::class.java) { ProvisioningKeys.decrypt(sealed.replace(pair.kid, "0000000000000000"), mine) }
        val none = assertThrows(ProvisioningException::class.java) { ProvisioningKeys.decrypt(sealed, emptyList()) }
        assertTrue("provisioning_decryption_key" in none.message!!, none.message)
        val parser = assertThrows(ProvisioningException::class.java) { parse(sealed) }
        assertTrue("organization key" in parser.message!!, parser.message)
    }

    @Test
    fun `only X25519 PEM keys are accepted`() {
        assertNull(ProvisioningKeys.privateKeys("not a key"))
        assertNull(ProvisioningKeys.privateKeys(opensslPublic))
        assertNull(ProvisioningKeys.privateKeys(opensslPrivate + "\n-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----"))
        assertNull(ProvisioningKeys.publicKey(opensslPrivate))
        assertNotNull(ProvisioningKeys.publicKey(opensslPublic))
    }

    @Test
    fun `the encrypted file follows the published schema`() {
        val schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
            .getSchema(File("schema/vpn-provisioning.schema.json").readText())
        val sealed = ProvisioningKeys.encrypt(example, ProvisioningKeys.publicKey(opensslPublic)!!)
        assertEquals(emptySet<Any>(), schema.validate(ObjectMapper().readTree(sealed)))
    }
}
