package com.pathfinder.vpn.tools.vpnconf

import com.pathfinder.vpn.config.format.ProvisioningCrypto
import com.pathfinder.vpn.config.format.ProvisioningException
import com.pathfinder.vpn.config.format.ProvisioningKeys
import com.pathfinder.vpn.config.format.ProvisioningParser
import com.pathfinder.vpn.config.format.ProvisioningPasswordException
import com.pathfinder.vpn.config.format.ProvisioningSignature
import com.pathfinder.vpn.config.format.ProvisioningSummary
import com.pathfinder.vpn.core.model.ProfileSource
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import java.util.Base64
import kotlin.system.exitProcess

private const val USAGE = """vpnconf: provisioning files for Pathfinder VPN

  encrypt FILE [-o OUT] [--iterations N]   protect FILE with a password
  encrypt FILE --to PUB.pem [-o OUT]       encrypt FILE for the key in provisioning_decryption_key
  decrypt FILE [--key KEY.pem] [-o OUT]    remove the encryption (writes clear-text keys)
  check FILE [--key KEY.pem]               read FILE as the app would and list what it changes
  keygen [-o KEY.pem]                      new EC P-256 signing key (and KEY.pub.pem for provisioning_signing_key)
  keygen --encryption [-o KEY.pem]         new X25519 key for provisioning_decryption_key (and KEY.pub.pem for --to)
  sign FILE --key KEY.pem                  write FILE.sig for a folder that requires signatures
  verify FILE --pubkey PUB.pem             check FILE.sig

Passwords: --password-env NAME, --password-file PATH, or typed at the prompt.
Without -o, encrypt and decrypt write to standard output."""

/** A problem with the input: printed without a stack trace. */
private class Failure(message: String, val code: Int = 1) : Exception(message)

fun main(args: Array<String>) {
    try {
        run(Args(args.toList()))
    } catch (e: Failure) {
        System.err.println(e.message)
        exitProcess(e.code)
    } catch (e: ProvisioningPasswordException) {
        System.err.println(e.message)
        exitProcess(1)
    } catch (e: ProvisioningException) {
        System.err.println(e.message)
        exitProcess(1)
    }
}

private fun run(a: Args) {
    when (a.command) {
        "encrypt" -> {
            val text = a.input().readText()
            a.option("--to")?.let { path ->
                val key = ProvisioningKeys.publicKey(File(path).readText()) ?: throw Failure("$path is not a PEM X25519 public key")
                a.write(ProvisioningKeys.encrypt(text, key))
                System.err.println("Encrypted for key ${ProvisioningKeys.kid(key)}")
                return
            }
            val iterations = a.option("--iterations")?.toIntOrNull() ?: ProvisioningCrypto.DEFAULT_ITERATIONS
            if (iterations !in ProvisioningCrypto.ITERATIONS) throw Failure("--iterations must be in ${ProvisioningCrypto.ITERATIONS}", 2)
            val password = a.password(confirm = true)
            if (password.size < 8) throw Failure("Use a password of at least 8 characters")
            a.write(ProvisioningCrypto.encrypt(text, password, iterations))
        }
        "decrypt" -> a.write(open(a.input().readText(), a) ?: throw Failure("The file is not encrypted"), private = true)
        "check" -> check(a)
        "keygen" -> {
            if (a.flag("--encryption")) {
                val out = File(a.option("-o") ?: "provisioning-key.pem")
                if (out.exists()) throw Failure("$out exists: not overwriting a key")
                val pair = ProvisioningKeys.generate()
                writePrivate(out, pair.privatePem)
                val pub = File(out.path.removeSuffix(".pem") + ".pub.pem")
                pub.writeText(pair.publicPem)
                System.err.println("Private key: $out (paste it into provisioning_decryption_key; keep it secret)\nPublic key: $pub (encrypt --to it)\nKey id: ${pair.kid}")
                return
            }
            val out = File(a.option("-o") ?: "signing-key.pem")
            if (out.exists()) throw Failure("$out exists: not overwriting a key")
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            writePrivate(out, pem("PRIVATE KEY", pair.private.encoded))
            val pub = File(out.path.removeSuffix(".pem") + ".pub.pem")
            pub.writeText(pem("PUBLIC KEY", pair.public.encoded))
            System.err.println("Private key: $out (keep it secret)\nPublic key: $pub (paste it into provisioning_signing_key)")
        }
        "sign" -> {
            val input = a.input()
            val key = privateKey(File(a.option("--key") ?: throw Failure("sign needs --key KEY.pem", 2)).readText())
            val algorithm = when (key.algorithm) { "EC" -> "SHA256withECDSA"; "RSA" -> "SHA256withRSA"; else -> "Ed25519" }
            val sig = Signature.getInstance(algorithm).run { initSign(key); update(input.readBytes()); sign() }
            File(input.path + ProvisioningSignature.SUFFIX).writeBytes(sig)
            System.err.println("Wrote ${input.path}${ProvisioningSignature.SUFFIX}: copy it to the folder before the file")
        }
        "verify" -> {
            val input = a.input()
            val key = ProvisioningSignature.publicKey(File(a.option("--pubkey") ?: throw Failure("verify needs --pubkey PUB.pem", 2)).readText())
                ?: throw Failure("Not a PEM public key")
            val sig = File(input.path + ProvisioningSignature.SUFFIX).takeIf { it.exists() } ?: throw Failure("No ${input.path}${ProvisioningSignature.SUFFIX}")
            if (!ProvisioningSignature.verify(input.readBytes(), sig.readBytes(), key)) throw Failure("The signature does NOT match")
            println("The signature matches")
        }
        else -> throw Failure(USAGE, if (a.command in setOf(null, "help", "-h", "--help")) 0 else 2)
    }
}

private fun check(a: Args) {
    var text = a.input().readText()
    val encrypted = ProvisioningCrypto.algorithm(text)
    text = open(text, a) ?: text
    when (encrypted) {
        ProvisioningCrypto.ALG -> println("Encrypted with a password: the password is right.")
        ProvisioningKeys.ALG -> println("Encrypted for an organization key: the key opens it.")
        else -> println("Not encrypted: the file holds keys in clear text.")
    }
    val parsed = ProvisioningParser.parse(text, ProfileSource.FILE_IMPORT, Instant.now()).getOrElse { throw Failure("Rejected: ${it.message}") }
    ProvisioningSummary.describe(parsed).forEach { println("- $it") }
    parsed.warnings.forEach { println("Warning: $it") }
    parsed.errors.forEach { println("Error: $it") }
    if (parsed.errors.isNotEmpty()) throw Failure("${parsed.errors.size} error(s): those items would be skipped")
}

/** The clear text of an encrypted [text] (asking for the password or reading --key), or null when it is not encrypted. */
private fun open(text: String, a: Args): String? = when (ProvisioningCrypto.algorithm(text)) {
    ProvisioningCrypto.ALG -> ProvisioningCrypto.decrypt(text, a.password(confirm = false))
    ProvisioningKeys.ALG -> {
        val path = a.option("--key") ?: throw Failure("The file is encrypted for an organization key: add --key KEY.pem", 2)
        val keys = ProvisioningKeys.privateKeys(File(path).readText()) ?: throw Failure("$path is not a PEM X25519 private key")
        ProvisioningKeys.decrypt(text, keys)
    }
    else -> null
}

private class Args(private val all: List<String>) {
    val command = all.firstOrNull()
    private val rest = all.drop(1)

    fun flag(name: String) = name in rest

    fun option(name: String): String? = rest.indexOf(name).takeIf { it >= 0 }?.let { rest.getOrNull(it + 1) ?: throw Failure("$name needs a value", 2) }

    fun input(): File {
        val valued = setOf("-o", "--iterations", "--key", "--pubkey", "--to", "--password-env", "--password-file")
        val name = rest.filterIndexed { i, s -> !s.startsWith("-") && rest.getOrNull(i - 1) !in valued }.firstOrNull()
            ?: throw Failure("$command needs a FILE", 2)
        return File(name).takeIf { it.isFile } ?: throw Failure("$name: no such file")
    }

    fun password(confirm: Boolean): CharArray {
        option("--password-env")?.let { return (System.getenv(it) ?: throw Failure("Environment variable $it is not set")).toCharArray() }
        option("--password-file")?.let { return File(it).readText().trimEnd('\n', '\r').toCharArray() }
        val console = System.console() ?: throw Failure("No terminal to ask for the password: use --password-env or --password-file", 2)
        val first = console.readPassword("Password: ") ?: throw Failure("No password")
        if (confirm && !first.contentEquals(console.readPassword("Password again: "))) throw Failure("The passwords don't match")
        return first
    }

    /** [private]: the text holds keys in clear. */
    fun write(text: String, private: Boolean = false) {
        val out = option("-o") ?: return print(text)
        if (private) writePrivate(File(out), text) else File(out).writeText(text)
        System.err.println("Wrote $out")
    }
}

/** Writes [text] so that only the owner can read it (Linux, macOS; Windows applies the folder's permissions). */
internal fun writePrivate(file: File, text: String) {
    val path = file.toPath()
    if ("posix" in path.fileSystem.supportedFileAttributeViews()) {
        val ownerOnly = PosixFilePermissions.fromString("rw-------")
        // Before the content is written; something like /dev/stdout is left alone.
        if (!file.exists()) {
            Files.createFile(path, PosixFilePermissions.asFileAttribute(ownerOnly))
        } else if (file.isFile) {
            Files.setPosixFilePermissions(path, ownerOnly)
        }
    }
    file.writeText(text)
}

private fun pem(type: String, der: ByteArray) =
    "-----BEGIN $type-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der) + "\n-----END $type-----\n"

/** A PKCS#8 "PRIVATE KEY" PEM, as keygen or `openssl genpkey` write it. */
private fun privateKey(pem: String): PrivateKey {
    if ("BEGIN EC PRIVATE KEY" in pem || "BEGIN RSA PRIVATE KEY" in pem) {
        throw Failure("Convert the key to PKCS#8 first: openssl pkcs8 -topk8 -nocrypt -in KEY.pem -out key-pkcs8.pem")
    }
    val der = Base64.getMimeDecoder().decode(pem.lineSequence().filterNot { it.startsWith("-----") }.joinToString(""))
    return listOf("EC", "RSA", "Ed25519").firstNotNullOfOrNull { runCatching { KeyFactory.getInstance(it).generatePrivate(PKCS8EncodedKeySpec(der)) }.getOrNull() }
        ?: throw Failure("Not a PKCS#8 private key")
}
