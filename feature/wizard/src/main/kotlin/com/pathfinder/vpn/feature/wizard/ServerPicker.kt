package com.pathfinder.vpn.feature.wizard

import com.pathfinder.vpn.core.model.nameKey
import java.util.Locale

/** One WireGuard server of a provider: its name ("se-got-wg-001", "CA#42"), address and key. */
data class ServerRelay(val name: String, val ipv4: String, val publicKey: String, val detail: String? = null)

data class ServerCity(val code: String, val name: String, val relays: List<ServerRelay>)

data class ServerCountry(val code: String, val name: String, val cities: List<ServerCity>) {
    val relays: List<ServerRelay> get() = cities.flatMap { it.relays }
}

/** Providers whose servers the wizard imports from an account. */
enum class ServerProvider { MULLVAD, PROTON }

/** Selection of a checkbox that stands for several servers. */
enum class Selection { NONE, SOME, ALL }

/** The provider's server tree and which servers are ticked (by name). */
data class ServerPicker(
    val countries: List<ServerCountry> = emptyList(),
    val loading: Boolean = false,
    val loadError: String? = null,
    val query: String = "",
    val selected: Set<String> = emptySet(),
    /** Country codes and "country-city" keys. */
    val expanded: Set<String> = emptySet(),
    val importing: Boolean = false,
) {
    sealed interface Row {
        val key: String
        data class Country(val country: ServerCountry, val selection: Selection, val chosen: Int, val expanded: Boolean) : Row {
            override val key get() = country.code
        }
        data class City(val country: ServerCountry, val city: ServerCity, val selection: Selection, val chosen: Int, val expanded: Boolean) : Row {
            override val key get() = cityKey(country, city)
        }
        data class Relay(val relay: ServerRelay, val selected: Boolean) : Row {
            override val key get() = relay.name
        }
    }

    /** Countries, cities and servers matching [query], each level cut down to its matches. */
    val visible: List<ServerCountry>
        get() {
            val q = query.trim().lowercase()
            if (q.isEmpty()) return countries
            return countries.mapNotNull { country ->
                if (q in country.name.lowercase() || q == country.code.lowercase()) return@mapNotNull country
                country.copy(
                    cities = country.cities.mapNotNull { city ->
                        if (q in city.name.lowercase()) city
                        else city.copy(relays = city.relays.filter { q in it.name.lowercase() }).takeIf { it.relays.isNotEmpty() }
                    },
                ).takeIf { it.cities.isNotEmpty() }
            }
        }

    /** The flat list the screen shows; a search opens everything it found. */
    fun rows(): List<Row> {
        val searching = query.isNotBlank()
        return visible.flatMap { country ->
            val open = searching || country.code in expanded
            listOf(row(country, open)) + if (!open) emptyList() else country.cities.flatMap { city ->
                val cityOpen = searching || cityKey(country, city) in expanded
                listOf(row(country, city, cityOpen)) +
                    if (cityOpen) city.relays.map { Row.Relay(it, it.name in selected) } else emptyList()
            }
        }
    }

    /** Ticks all of [relays] unless they all are already; then unticks them. */
    fun toggle(relays: List<ServerRelay>): ServerPicker {
        val names = relays.map { it.name }
        return copy(selected = if (selected.containsAll(names)) selected - names.toSet() else selected + names)
    }

    fun toggleExpanded(key: String) = copy(expanded = if (key in expanded) expanded - key else expanded + key)

    /** The ticked servers with their city, in list order. */
    val chosen: List<Pair<ServerCity, ServerRelay>>
        get() = countries.flatMap { country -> country.cities.flatMap { city -> city.relays.filter { it.name in selected }.map { city to it } } }

    private fun row(country: ServerCountry, open: Boolean): Row.Country {
        val relays = country.relays
        val count = relays.count { it.name in selected }
        return Row.Country(country, selection(count, relays.size), count, open)
    }

    private fun row(country: ServerCountry, city: ServerCity, open: Boolean): Row.City {
        val count = city.relays.count { it.name in selected }
        return Row.City(country, city, selection(count, city.relays.size), count, open)
    }

    private fun selection(count: Int, total: Int) = when (count) {
        0 -> Selection.NONE
        total -> Selection.ALL
        else -> Selection.SOME
    }

    companion object {
        /** More would bury Home; a whole country can be imported in a few rounds. */
        const val MAX_IMPORT = 100

        fun cityKey(country: ServerCountry, city: ServerCity) = "${country.code}-${city.code}"

        /** "Gothenburg (se-got-wg-001)", with " 2", " 3"… when taken; the name is added to [taken]. */
        fun profileName(city: ServerCity, relay: ServerRelay, taken: MutableSet<String>): String {
            val base = "${city.name} (${relay.name})"
            val name = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { nameKey(it) !in taken }
            taken += nameKey(name)
            return name
        }

        /** "Canada" for "CA"; Proton writes the United Kingdom as "UK". */
        fun countryName(code: String): String {
            val iso = if (code.equals("UK", ignoreCase = true)) "GB" else code.uppercase()
            return Locale("", iso).getDisplayCountry(Locale.getDefault()).ifBlank { code }
        }
    }
}
