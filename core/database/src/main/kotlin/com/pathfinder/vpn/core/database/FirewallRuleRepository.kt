package com.pathfinder.vpn.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.pathfinder.vpn.core.model.FirewallRule
import com.pathfinder.vpn.core.model.ProfileSource
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** User, provisioning-file and managed payload rules; an id is unique per source. The firewall_rules key's rules live in the policy. */
interface FirewallRuleRepository {
    fun observeAll(): Flow<List<FirewallRule>>
    suspend fun upsert(rule: FirewallRule)

    /** Deletes the user's rule [id]; other sources' rules change only through [replaceSource]. */
    suspend fun delete(id: String)

    /** Makes [rules] the only rules from [source]; returns how many rows changed or went away. */
    suspend fun replaceSource(source: ProfileSource, rules: List<FirewallRule>): Int
}

@Entity(tableName = "firewall_rules", primaryKeys = ["source", "id"])
internal data class FirewallRuleEntity(
    val id: String,
    val enabled: Boolean,
    val action: String,
    val direction: String,
    @ColumnInfo(name = "app_package") val appPackage: String?,
    val protocol: String,
    val destination: String?,
    val ports: String?,
    val priority: Int,
    val source: String,
)

@Dao
internal interface FirewallRuleDao {
    @Query("SELECT * FROM firewall_rules ORDER BY priority, id")
    fun observeAll(): Flow<List<FirewallRuleEntity>>

    @Query("SELECT * FROM firewall_rules WHERE source = :source")
    suspend fun bySource(source: String): List<FirewallRuleEntity>

    @Upsert
    suspend fun upsert(rules: List<FirewallRuleEntity>)

    @Query("DELETE FROM firewall_rules WHERE source = :source AND id IN (:ids)")
    suspend fun delete(source: String, ids: List<String>)

    @Transaction
    suspend fun replaceSource(source: String, rules: List<FirewallRuleEntity>): Int {
        val old = bySource(source).associateBy { it.id }
        val gone = old.keys - rules.mapTo(HashSet()) { it.id }
        val changed = rules.filter { old[it.id] != it }
        if (gone.isNotEmpty()) delete(source, gone.toList())
        if (changed.isNotEmpty()) upsert(changed)
        return gone.size + changed.size
    }
}

internal class RoomFirewallRuleRepository @Inject constructor(private val dao: FirewallRuleDao) : FirewallRuleRepository {
    override fun observeAll(): Flow<List<FirewallRule>> = dao.observeAll().map { rows -> rows.mapNotNull { it.toModel() } }
    override suspend fun upsert(rule: FirewallRule) = dao.upsert(listOf(rule.toEntity()))
    override suspend fun delete(id: String) = dao.delete(ProfileSource.USER.name, listOf(id))
    override suspend fun replaceSource(source: ProfileSource, rules: List<FirewallRule>) =
        dao.replaceSource(source.name, rules.map { it.copy(source = source).toEntity() })
}

private fun FirewallRuleEntity.toModel() = runCatching {
    FirewallRule(
        id = id,
        enabled = enabled,
        action = FirewallRule.Action.valueOf(action),
        direction = FirewallRule.Direction.valueOf(direction),
        appPackage = appPackage,
        protocol = FirewallRule.L4.valueOf(protocol),
        destination = destination,
        ports = ports,
        priority = priority,
        source = ProfileSource.valueOf(source),
    )
}.getOrNull()

private fun FirewallRule.toEntity() = FirewallRuleEntity(
    id = id,
    enabled = enabled,
    action = action.name,
    direction = direction.name,
    appPackage = appPackage,
    protocol = protocol.name,
    destination = destination,
    ports = ports,
    priority = priority,
    source = source.name,
)
