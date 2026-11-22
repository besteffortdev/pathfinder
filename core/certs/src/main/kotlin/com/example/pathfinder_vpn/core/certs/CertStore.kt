package com.example.pathfinder_vpn.core.certs

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.security.KeyChain
import android.security.KeyChainException
import com.example.pathfinder_vpn.core.model.CertRef
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** A client certificate from the Android credential store: the key never leaves it, only signs. */
class ClientCredential(val alias: String, val privateKey: PrivateKey, val chain: List<X509Certificate>)

/**
 * KeyChain access (design section 3, core/certs). An app may use an alias only after the user
 * picked it in [chooseAlias], or after the device admin granted it to this app.
 */
interface CertStore {
    /** Throws [CertUnavailableException] with a message for the user. */
    suspend fun load(ref: CertRef): ClientCredential
}

class CertUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal class KeyChainCertStore @Inject constructor(@ApplicationContext private val context: Context) : CertStore {
    override suspend fun load(ref: CertRef): ClientCredential = withContext(Dispatchers.IO) {
        val alias = ref.keyChainAlias
        try {
            val key = KeyChain.getPrivateKey(context, alias)
            val chain = KeyChain.getCertificateChain(context, alias)
            if (key == null || chain.isNullOrEmpty()) {
                throw CertUnavailableException("The certificate '$alias' is not installed, or this app may not use it: pick it again in the profile")
            }
            KnownAliases.remember(context, alias)
            ClientCredential(alias, key, chain.toList())
        } catch (e: KeyChainException) {
            throw CertUnavailableException("The certificate '$alias' could not be read: ${e.message}", e)
        } catch (e: InterruptedException) {
            throw CertUnavailableException("Reading the certificate '$alias' was interrupted", e)
        }
    }
}

/**
 * The system picker, which also grants this app the chosen alias (remembered in [KnownAliases]).
 * [server] (host:port) tells Android which server asks, so a device admin can answer for the user.
 * [preselect] suggests an alias (for a profile the admin provisioned). Null when the user cancels.
 */
suspend fun chooseAlias(activity: Activity, preselect: String? = null, server: String? = null): String? = suspendCancellableCoroutine { cont ->
    val uri = server?.let { Uri.parse("https://$it") }
    KeyChain.choosePrivateKeyAlias(activity, { alias ->
        alias?.let { KnownAliases.remember(activity, it) }
        if (cont.isActive) cont.resume(alias)
    }, null, null, uri, preselect)
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class CertsModule {
    @Binds
    abstract fun certStore(impl: KeyChainCertStore): CertStore
}
