package com.example.pathfinder_vpn.feature.settings

import com.example.pathfinder_vpn.core.designsystem.appString
import androidx.compose.ui.res.stringResource
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.security.KeyChain
import android.security.KeyChainException
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.pathfinder_vpn.core.certs.chooseAlias
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.model.Profile
import com.example.pathfinder_vpn.core.model.ProtocolSettings
import com.example.pathfinder_vpn.core.model.ProtocolSettings.Ikev2.Auth
import com.example.pathfinder_vpn.core.secrets.SecretStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.security.interfaces.ECKey
import java.security.interfaces.RSAKey
import java.text.DateFormat
import java.util.Base64
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One client certificate the app knows of, and whether it can use it. */
data class CertificateInfo(
    /** The credential store alias, or the PKCS#12 file of an SSL VPN profile. */
    val source: String,
    val usedBy: List<String>,
    val subject: String? = null,
    val issuer: String? = null,
    val validUntil: Date? = null,
    val key: String? = null,
    /** Why the app can't use it, or null when it can. */
    val problem: String? = null,
) {
    val expired: Boolean get() = validUntil?.before(Date()) == true
}

/**
 * Troubleshooting → Client certificates. Android shows an app only the credential store aliases
 * the user picked for it or the device admin granted, so this lists the ones profiles refer to
 * (plus any picked here) and checks each; the system picker lists every installed certificate.
 */
@HiltViewModel
class CertificatesViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val profiles: ProfileRepository,
    private val secrets: SecretStore,
) : ViewModel() {
    private val _certificates = MutableStateFlow<List<CertificateInfo>?>(null)
    val certificates: StateFlow<List<CertificateInfo>?> = _certificates
    private val picked = mutableListOf<String>()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch { _certificates.value = load() }
    }

    fun picked(alias: String) {
        if (alias !in picked) picked += alias
        refresh()
    }

    private suspend fun load(): List<CertificateInfo> = withContext(Dispatchers.IO) {
        val all = profiles.observeAll().first()
        val byAlias = linkedMapOf<String, MutableList<String>>()
        all.forEach { p -> p.clientAlias()?.let { byAlias.getOrPut(it) { mutableListOf() } += p.name } }
        picked.forEach { byAlias.getOrPut(it) { mutableListOf() } }
        val keyChain = byAlias.map { (alias, users) -> keyChainInfo(alias, users) }
        val files = all.mapNotNull { p ->
            val s = p.settings as? ProtocolSettings.SslVpn ?: return@mapNotNull null
            val ref = s.clientPkcs12Ref ?: return@mapNotNull null
            pkcs12Info(p, secrets.get(ref), s.clientPkcs12PasswordRef?.let { secrets.get(it) })
        }
        keyChain + files
    }

    private fun keyChainInfo(alias: String, users: List<String>): CertificateInfo {
        val base = CertificateInfo(source = appString(R.string.settings_credential_store, alias), usedBy = users)
        return try {
            val chain = KeyChain.getCertificateChain(context, alias)
            val leaf = chain?.firstOrNull()
                ?: return base.copy(problem = appString(R.string.settings_not_installed_or_this_app_may))
            val key = KeyChain.getPrivateKey(context, alias)
            base.describe(leaf).copy(problem = if (key == null) appString(R.string.settings_the_certificate_is_visible_but_its) else null)
        } catch (e: KeyChainException) {
            base.copy(problem = appString(R.string.settings_can_t_be_read, e.message))
        } catch (_: InterruptedException) {
            base.copy(problem = appString(R.string.settings_reading_it_was_interrupted))
        }
    }

    private fun pkcs12Info(profile: Profile, base64: String?, password: String?): CertificateInfo {
        val base = CertificateInfo(source = appString(R.string.settings_pkcs_12_file_in_the_profile), usedBy = listOf(profile.name))
        if (base64 == null) return base.copy(problem = appString(R.string.settings_the_file_is_missing_from_the))
        return runCatching {
            val store = KeyStore.getInstance("PKCS12").apply {
                load(ByteArrayInputStream(Base64.getDecoder().decode(base64)), password.orEmpty().toCharArray())
            }
            val alias = store.aliases().toList().firstOrNull { store.isKeyEntry(it) }
                ?: return base.copy(problem = appString(R.string.settings_the_file_holds_no_private_key))
            base.describe(store.getCertificate(alias) as X509Certificate)
        }.getOrElse { base.copy(problem = appString(R.string.settings_the_file_doesn_t_open_with)) }
    }

    private fun CertificateInfo.describe(cert: X509Certificate) = copy(
        subject = commonName(cert.subjectX500Principal.name),
        issuer = commonName(cert.issuerX500Principal.name),
        validUntil = cert.notAfter,
        key = when (val k = cert.publicKey) {
            is RSAKey -> "RSA ${k.modulus.bitLength()}"
            is ECKey -> "EC ${k.params.order.bitLength()}"
            else -> k.algorithm
        },
    )

    /** "CN=alice,O=Example" -> "alice", or the whole name without a CN. */
    private fun commonName(dn: String): String =
        CN.find(dn)?.groupValues?.get(1)?.replace("\\", "")?.trim()?.takeIf { it.isNotEmpty() } ?: dn

    private companion object {
        /** The CN of an RFC 2253 name; escaped commas ("\,") stay inside the value. */
        val CN = Regex("""(?:^|,)\s*CN=((?:\\.|[^,])*)""", RegexOption.IGNORE_CASE)
    }
}

/** The credential store alias a profile signs with, if any. */
private fun Profile.clientAlias(): String? = when (val s = settings) {
    is ProtocolSettings.OpenVpn -> s.clientCert?.keyChainAlias
    is ProtocolSettings.SslVpn -> s.clientCert?.keyChainAlias
    is ProtocolSettings.Ikev2 -> when (val a = s.auth) {
        is Auth.EapTls -> a.clientCert.keyChainAlias
        is Auth.Certificate -> a.clientCert.keyChainAlias
        is Auth.CertificateAndEap -> a.clientCert.keyChainAlias
        else -> null
    }
    else -> null
}

@Composable
internal fun CertificatesPage(viewModel: CertificatesViewModel = hiltViewModel()) {
    val certificates by viewModel.certificates.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Text(
        stringResource(R.string.settings_android_shows_the_app_only_the),
        style = MaterialTheme.typography.bodySmall,
    )
    var message by remember { mutableStateOf<String?>(null) }
    Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            val activity = context.findActivity() ?: return@OutlinedButton
            scope.launch {
                val alias = chooseAlias(activity)
                // Android returns nothing at once when no client certificate is installed.
                message = if (alias == null) appString(R.string.settings_no_certificate_picked_if_android_showed) else null
                alias?.let(viewModel::picked)
            }
        }) { Text(stringResource(R.string.settings_check_a_certificate_on_this_device)) }
        OutlinedButton(onClick = viewModel::refresh) { Text(stringResource(R.string.settings_check_again)) }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
    when (val list = certificates) {
        null -> Text(stringResource(R.string.settings_checking))
        emptyList<CertificateInfo>() -> Text(stringResource(R.string.settings_no_profile_uses_a_client_certificate))
        else -> list.forEach { CertificateCard(it) }
    }
}

@Composable
private fun CertificateCard(info: CertificateInfo) {
    val format = DateFormat.getDateInstance(DateFormat.MEDIUM)
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(info.subject ?: info.source, style = MaterialTheme.typography.titleSmall)
            if (info.subject != null) Text(info.source, style = MaterialTheme.typography.bodySmall)
            info.issuer?.let { Text(stringResource(R.string.settings_issued_by, it), style = MaterialTheme.typography.bodySmall) }
            info.validUntil?.let {
                Text(
                    (if (info.expired) stringResource(R.string.settings_expired_on) else stringResource(R.string.settings_valid_until)) + format.format(it),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (info.expired) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            info.key?.let { Text(stringResource(R.string.settings_key, it), style = MaterialTheme.typography.bodySmall) }
            Text(
                if (info.usedBy.isEmpty()) stringResource(R.string.settings_not_used_by_a_profile) else stringResource(R.string.settings_used_by, info.usedBy.joinToString()),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                info.problem ?: stringResource(R.string.settings_this_app_can_use_it),
                style = MaterialTheme.typography.bodySmall,
                color = if (info.problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
