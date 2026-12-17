package com.pathfinder.vpn.tunnel.ikev2

import com.pathfinder.vpn.core.model.CertRef
import com.pathfinder.vpn.core.model.ProtocolSettings.Ikev2
import com.pathfinder.vpn.core.model.VpnEdition
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SelectedAlgorithmsTest {
    @Test
    fun `only the last selected transforms survive`() {
        val lines = sequenceOf(
            "configured proposals: IKE:AES_CBC_128",
            "[CFG] selected proposal: IKE:AES_GCM_16_256/PRF_HMAC_SHA2_384/ECP_384",
            "[CFG] selected proposal: ESP:AES_GCM_16_128",
            "[CFG] selected proposal: ESP:AES_GCM_16_256/NO_EXT_SEQ",
            "[CFG] selected proposal: ESP:AES_CBC_128 other text",
        )
        assertEquals(listOf("IKE:AES_GCM_16_256/PRF_HMAC_SHA2_384/ECP_384", "ESP:AES_GCM_16_256/NO_EXT_SEQ"), parseSelectedAlgorithms(lines))
    }

    @Test
    fun `pilot requests strict parsing for both transforms`() {
        val settings = Ikev2(
            server = "gw", auth = Ikev2.Auth.Certificate(CertRef("cert")),
            ikeProposal = VpnEdition.IKE, espProposal = VpnEdition.ESP,
        )
        val config = Ikev2Config.build(settings, null, null, null, strict = true)
        assertTrue("strict_proposals=\"1\"" in config)
        assertTrue("ike_proposal=\"${VpnEdition.IKE}\"" in config)
        assertTrue("esp_proposal=\"${VpnEdition.ESP}\"" in config)
    }
}
