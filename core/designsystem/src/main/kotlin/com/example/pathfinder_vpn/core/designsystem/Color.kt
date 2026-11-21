package com.example.pathfinder_vpn.core.designsystem

import androidx.compose.ui.graphics.Color

// Compass Shield palette (icon&style/PATHFINDER_VPN_STYLE.md section 2). Screens use the color
// scheme or VpnStatusColors, not these directly.
val Navy900 = Color(0xFF0E1C2F)
val Navy700 = Color(0xFF1C3555)
val Navy500 = Color(0xFF2C4C74)
// Dialogs, menus and other raised containers: Navy500 and Steel300 left secondary, amber and error
// text under 4.5:1 there (4.0 and 3.4), so these sit between the surface and the raised tone.
val Navy600 = Color(0xFF254266)
val Amber500 = Color(0xFFF5A524)
val Amber700 = Color(0xFFC4841D)
val Amber900 = Color(0xFF8A5A00)
val Steel100 = Color(0xFFE8EEF5)
val Steel200 = Color(0xFFDBE3EC)
val Steel300 = Color(0xFFB6C4D6)
val Steel400 = Color(0xFF9FB2C8)
// Borders of text fields and outlined buttons: at least 3:1 against the dark surfaces, dialogs included.
val Steel500 = Color(0xFF8A9DB5)
val Slate600 = Color(0xFF4A5A6E)
val Mist50 = Color(0xFFF3F5F8)

// VPN status
val ConnectedDark = Color(0xFF2DD4BF)
val ConnectedLight = Color(0xFF0F766E)
val ConnectingDark = Amber500
val ConnectingLight = Amber900
val DisconnectedDark = Steel400
val DisconnectedLight = Slate600
val ErrorDark = Color(0xFFFFB4AB)
val ErrorLight = Color(0xFFBA1A1A)
