package com.example.pathfinder_vpn.config.importer

import com.example.pathfinder_vpn.config.format.ExportContent
import com.example.pathfinder_vpn.config.format.ExportedFile
import com.example.pathfinder_vpn.config.format.ProvisioningWriter
import com.example.pathfinder_vpn.core.database.FailoverGroupRepository
import com.example.pathfinder_vpn.core.database.FirewallRuleRepository
import com.example.pathfinder_vpn.core.database.ProfileRepository
import com.example.pathfinder_vpn.core.datastore.SettingsRepository
import com.example.pathfinder_vpn.core.model.secretRefs
import com.example.pathfinder_vpn.core.secrets.SecretStore
import javax.inject.Inject
import kotlinx.coroutines.flow.first

/**
 * Everything the user owns on this device as a provisioning file, for the Import screen's
 * Export: the same format a file import reads, so it restores on another device.
 */
class ProvisioningExporter @Inject internal constructor(
    private val profiles: ProfileRepository,
    private val groups: FailoverGroupRepository,
    private val rules: FirewallRuleRepository,
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
) {
    suspend fun export(): ExportedFile {
        val all = profiles.observeAll().first()
        // Locked profiles are left out by the writer: don't decrypt their secrets at all.
        val values = all.filter { !it.locked }.flatMap { it.settings.secretRefs() }.associateWith { secrets.get(it) }
        val user = settings.settings.first()
        val content = ExportContent(
            profiles = all,
            groups = groups.observeAll().first(),
            firewallRules = rules.observeAll().first(),
            dnsFilter = user.dnsFilter,
            defaultTarget = user.defaultTarget,
            killSwitch = user.killSwitch,
            firewallBlockByDefault = user.firewallBlockByDefault,
        )
        return ProvisioningWriter.write(content) { values[it] }
    }
}
