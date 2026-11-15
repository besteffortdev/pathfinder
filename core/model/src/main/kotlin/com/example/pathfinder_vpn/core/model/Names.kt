package com.example.pathfinder_vpn.core.model

import java.util.Locale

/**
 * Profile and group names are unique together, ignoring case and outer spaces, so a name can
 * stand for either one (a default connection given by name, for example).
 */
fun nameKey(name: String): String = name.trim().lowercase(Locale.ROOT)

/** The profile or group, other than the excepted ones, already called [name]; null when the name is free. */
fun nameOwner(
    name: String,
    profiles: List<Profile>,
    groups: List<FailoverGroup>,
    exceptProfileId: String? = null,
    exceptGroupId: String? = null,
): ConnectTarget? {
    val key = nameKey(name)
    profiles.firstOrNull { it.id != exceptProfileId && nameKey(it.name) == key }?.let { return ConnectTarget.Single(it.id) }
    groups.firstOrNull { it.id != exceptGroupId && nameKey(it.name) == key }?.let { return ConnectTarget.Group(it.id) }
    return null
}

/**
 * A default connection as an admin writes it: "profile:<id or name>", "group:<id or name>", or
 * a bare id or name. Ids win over names; a bare value tries profiles before groups.
 */
fun resolveTarget(ref: String, profiles: List<Profile>, groups: List<FailoverGroup>): ConnectTarget? {
    val parsed = ConnectTarget.parse(ref.trim())
    val value = when (parsed) {
        is ConnectTarget.Single -> parsed.profileId
        is ConnectTarget.Group -> parsed.groupId
        null -> ref
    }.trim()
    val anyProfile = if (parsed is ConnectTarget.Group) emptyList() else profiles
    val anyGroup = if (parsed is ConnectTarget.Single) emptyList() else groups
    val key = nameKey(value)
    return anyProfile.firstOrNull { it.id == value }?.let { ConnectTarget.Single(it.id) }
        ?: anyGroup.firstOrNull { it.id == value }?.let { ConnectTarget.Group(it.id) }
        ?: anyProfile.firstOrNull { nameKey(it.name) == key }?.let { ConnectTarget.Single(it.id) }
        ?: anyGroup.firstOrNull { nameKey(it.name) == key }?.let { ConnectTarget.Group(it.id) }
}
