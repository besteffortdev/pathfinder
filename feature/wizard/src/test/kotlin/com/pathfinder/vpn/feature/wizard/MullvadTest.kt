package com.pathfinder.vpn.feature.wizard

import com.pathfinder.vpn.config.parsers.WireGuardConfParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class MullvadTest {
    init { TestStrings.install(R.string::class.java) }

    private val key = "ofyfRvMPB0PPIGGItNL+5tNdvTKXuWye5CfjPgPNvQ8="

    // The shape of https://api.mullvad.net/public/relays/wireguard/v1/ (trimmed).
    private val json = """
        {"countries":[
          {"name":"Albania","code":"al","cities":[
            {"name":"Tirana","code":"tia","latitude":41.3,"longitude":19.8,"relays":[
              {"hostname":"al-tia-wg-001","ipv4_addr_in":"45.142.26.2","ipv6_addr_in":"2a04:27c0:0:e::f001","public_key":"$key","multihop_port":3494}
            ]}
          ]},
          {"name":"Sweden","code":"se","cities":[
            {"name":"Gothenburg","code":"got","relays":[
              {"hostname":"se-got-wg-001","ipv4_addr_in":"185.213.154.66","public_key":"$key"},
              {"hostname":"se-got-wg-002","ipv4_addr_in":"185.213.154.67","public_key":"$key"}
            ]},
            {"name":"Malmö","code":"mma","relays":[
              {"hostname":"se-mma-wg-001","ipv4_addr_in":"193.138.218.220","public_key":"$key"}
            ]},
            {"name":"Empty","code":"emp","relays":[]}
          ]},
          {"name":"Nowhere","code":"xx","cities":[]}
        ]}
    """.trimIndent()

    private val countries = Mullvad.parseRelays(json)

    @Test
    fun `the relay list keeps countries and cities with servers`() {
        assertEquals(listOf("al", "se"), countries.map { it.code })
        assertEquals(listOf("Gothenburg", "Malmö"), countries[1].cities.map { it.name })
        assertEquals(MullvadRelay("al-tia-wg-001", "45.142.26.2", key), countries[0].cities[0].relays[0])
    }

    @Test
    fun `account numbers are 16 digits, spaces allowed`() {
        assertEquals("1234567890123456", Mullvad.accountNumber(" 1234 5678 9012 3456 "))
        assertNull(Mullvad.accountNumber("123456789012345"))
        assertNull(Mullvad.accountNumber("12345678901234ab"))
    }

    @Test
    fun `a registration answers with addresses, anything else is an error`() {
        assertEquals(listOf("10.66.1.2/32", "fc00:bbbb:bbbb:bb01::3:102/128"), Mullvad.parseAddresses("10.66.1.2/32,fc00:bbbb:bbbb:bb01::3:102/128\n"))
        val refused = assertThrows<MullvadRefused> { Mullvad.parseAddresses("You have too many WireGuard keys") }
        assertEquals("You have too many WireGuard keys", refused.message)
        assertThrows<MullvadRefused> { Mullvad.parseAddresses("") }
    }

    @Test
    fun `the generated conf goes through the WireGuard parser`() {
        val relay = countries[1].cities[0].relays[0]
        val conf = WireGuardConfParser.parse(Mullvad.conf(relay, key, listOf("10.66.1.2/32", "fc00::1/128"))).getOrThrow()
        assertEquals(listOf("10.66.1.2/32", "fc00::1/128"), conf.addresses)
        assertEquals(listOf("10.64.0.1"), conf.dnsServers)
        val peer = conf.peers.single()
        assertEquals("185.213.154.66:51820", peer.endpoint)
        assertEquals(listOf("0.0.0.0/0", "::/0"), peer.allowedIps)
    }

    @Test
    fun `profile names avoid taken ones`() {
        val city = countries[1].cities[0]
        val taken = mutableSetOf("gothenburg (se-got-wg-001)")
        assertEquals("Gothenburg (se-got-wg-001) 2", Mullvad.profileName(city, city.relays[0], taken))
        assertEquals("Gothenburg (se-got-wg-001) 3", Mullvad.profileName(city, city.relays[0], taken))
    }

    @Test
    fun `a country box ticks all its servers, then unticks them`() {
        var picker = MullvadPicker(countries = countries)
        val sweden = countries[1]
        picker = picker.toggle(sweden.cities[0].relays)
        val rows = picker.toggleExpanded("se").rows()
        val country = rows.filterIsInstance<MullvadPicker.Row.Country>().single { it.country.code == "se" }
        assertEquals(Selection.SOME, country.selection)
        assertEquals(2, country.chosen)
        assertEquals(Selection.ALL, rows.filterIsInstance<MullvadPicker.Row.City>().first().selection)
        // Cities show only once the country is open; servers only once the city is.
        assertTrue(rows.none { it is MullvadPicker.Row.Relay })

        picker = picker.toggle(sweden.relays)
        assertEquals(listOf("se-got-wg-001", "se-got-wg-002", "se-mma-wg-001"), picker.chosen.map { it.second.hostname })
        assertEquals(listOf("Gothenburg", "Gothenburg", "Malmö"), picker.chosen.map { it.first.name })
        assertEquals(emptySet<String>(), picker.toggle(sweden.relays).selected)
    }

    @Test
    fun `a search cuts the tree to its matches and opens it`() {
        val byCity = MullvadPicker(countries = countries, query = "malm").rows()
        assertEquals(listOf("c:se", "t:se-mma", "r:se-mma-wg-001"), byCity.map { it.tag() })
        val byHost = MullvadPicker(countries = countries, query = "got-wg-002").rows()
        assertEquals(listOf("c:se", "t:se-got", "r:se-got-wg-002"), byHost.map { it.tag() })
        val byCountry = MullvadPicker(countries = countries, query = "alban").rows()
        assertEquals(3, byCountry.size)
    }

    private fun MullvadPicker.Row.tag() = when (this) {
        is MullvadPicker.Row.Country -> "c:$key"
        is MullvadPicker.Row.City -> "t:$key"
        is MullvadPicker.Row.Relay -> "r:$key"
    }
}
