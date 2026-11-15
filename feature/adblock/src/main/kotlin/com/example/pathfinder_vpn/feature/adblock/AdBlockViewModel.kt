package com.example.pathfinder_vpn.feature.adblock

import com.example.pathfinder_vpn.core.designsystem.appString
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pathfinder_vpn.config.managed.ManagedPolicyRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.DnsFilterSettings
import com.example.pathfinder_vpn.core.model.DnsFilterSettings.Mode
import com.example.pathfinder_vpn.core.model.Domains
import com.example.pathfinder_vpn.core.model.IpBytes
import com.example.pathfinder_vpn.core.model.ManagedPolicy
import com.example.pathfinder_vpn.core.model.effectiveDnsFilter
import com.example.pathfinder_vpn.tunnel.packet.BlocklistStatus
import com.example.pathfinder_vpn.tunnel.packet.BlocklistStore
import com.example.pathfinder_vpn.tunnel.packet.BlocklistUpdater
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The form, as text: one entry per line. */
data class AdBlockForm(
    val enabled: Boolean = false,
    val mode: Mode = Mode.UPSTREAM_FILTERING_DNS,
    val upstream: String = "",
    val blocklistUrls: String = "",
    val allowlist: String = "",
    val denylist: String = "",
    val blockDoh: Boolean = false,
    val error: String? = null,
    val saved: Boolean = false,
)

/** Known filtering resolvers and lists, offered as one-tap choices. */
data class Preset(val label: String, val values: List<String>)

@HiltViewModel
class AdBlockViewModel @Inject constructor(
    private val settings: SettingsRepository,
    policyRepository: ManagedPolicyRepository,
    store: BlocklistStore,
    private val updater: BlocklistUpdater,
) : ViewModel() {
    val policy: StateFlow<ManagedPolicy> = policyRepository.policy
    val lists: StateFlow<List<BlocklistStatus>> = store.status
    val updating: StateFlow<Boolean> = store.updating
    val blockedDomains: StateFlow<Int> = store.domains.map { it.size }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** What is in effect once the managed policy has had its say. */
    val effective: StateFlow<DnsFilterSettings> = combine(settings.settings, policy) { user, managed -> effectiveDnsFilter(user.dnsFilter, managed) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DnsFilterSettings())

    private val _form = MutableStateFlow(AdBlockForm())
    val form: StateFlow<AdBlockForm> = _form

    init {
        viewModelScope.launch {
            val s = settings.settings.first().dnsFilter
            _form.value = AdBlockForm(
                s.enabled, s.mode, s.upstream.joinToString("\n"), s.blocklistUrls.joinToString("\n"),
                s.allowlist.joinToString("\n"), s.denylist.joinToString("\n"), s.blockDoh,
            )
        }
    }

    fun change(update: (AdBlockForm) -> AdBlockForm) = _form.update { update(it).copy(error = null, saved = false) }

    fun save() {
        val f = _form.value
        val upstream = f.upstream.entries()
        val urls = f.blocklistUrls.entries()
        val allow = f.allowlist.entries().map { it.removePrefix("*.") }
        val deny = f.denylist.entries().map { it.removePrefix("*.") }
        val problem = upstream.firstOrNull { IpBytes.parse(it) == null && !isHttps(it) }?.let { appString(R.string.adblock_is_neither_an_ip_address_nor, it) }
            ?: upstream.count(::isHttps).takeIf { it > 1 }?.let { appString(R.string.adblock_use_one_dns_over_https_url) }
            ?: urls.firstOrNull { !isHttps(it) }?.let { appString(R.string.adblock_is_not_an_https_url, it) }
            ?: (allow + deny).firstOrNull { !Domains.isName(it) }?.let { appString(R.string.adblock_is_not_a_domain_name, it) }
            ?: appString(R.string.adblock_choose_a_filtering_dns).takeIf { f.enabled && f.mode == Mode.UPSTREAM_FILTERING_DNS && upstream.isEmpty() && policy.value.dnsFilterUpstream.isEmpty() }
            ?: appString(R.string.adblock_add_at_least_one_blocklist).takeIf { f.enabled && f.mode == Mode.LOCAL_BLOCKLIST && urls.isEmpty() && policy.value.dnsBlocklistUrls.isEmpty() }
        if (problem != null) return _form.update { it.copy(error = problem) }
        viewModelScope.launch {
            settings.setDnsFilter(DnsFilterSettings(f.enabled, f.mode, upstream, urls, allow.map(Domains::normalize), deny.map(Domains::normalize), f.blockDoh))
            _form.update { it.copy(saved = true) }
        }
    }

    fun updateLists() = updater.updateNow()

    private fun isHttps(text: String) = text.startsWith("https://") && text.length > 8 && text.none(Char::isWhitespace)

    companion object {
        val RESOLVERS = listOf(
            Preset("AdGuard DNS", listOf("94.140.14.14", "94.140.15.15", "2a10:50c0::ad1:ff", "2a10:50c0::ad2:ff")),
            Preset("AdGuard DNS over HTTPS", listOf("https://dns.adguard-dns.com/dns-query")),
            Preset(appString(R.string.adblock_mullvad_ad_blocking_https), listOf("https://adblock.dns.mullvad.net/dns-query")),
            Preset(appString(R.string.adblock_cloudflare_for_families), listOf("1.1.1.3", "1.0.0.3", "2606:4700:4700::1113", "2606:4700:4700::1003")),
        )
        val LISTS = listOf(
            Preset("StevenBlack unified hosts", listOf("https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts")),
            Preset("AdGuard DNS filter", listOf("https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt")),
            Preset("OISD small", listOf("https://small.oisd.nl/domainswild")),
        )
    }
}

private fun String.entries() = split('\n', ',', ' ', '\t', ';').map(String::trim).filter(String::isNotEmpty).distinct()
