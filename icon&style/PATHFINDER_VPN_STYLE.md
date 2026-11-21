# Pathfinder VPN — Android Style Guide

> **For the coding assistant:** This file is the visual source of truth for the Pathfinder VPN Android app (Kotlin + Jetpack Compose, Material 3). Use these exact colors, fonts, shapes and icon assets. Don't make up new brand colors or add gradients. Put new tokens in the theme files below instead of hard-coding them in screens.

---

## 1. Brand concept

**"Compass Shield."** A compass needle inside a shield: *find your way, stay protected.*

- **Navy** is the base. It stands for night, calm and privacy.
- **Amber** is the one accent. It's the compass needle, so it marks direction and the main action.
- **Pale steel** is for secondary marks and text on dark backgrounds.
- The look is flat, with depth from layered tones rather than gradients, glows or glassmorphism.
- Use amber sparingly. Ideally there's one amber element per screen, usually the Connect button or the active state.

---

## 2. Color palette

### Brand colors (from the icon)

| Token            | Hex       | Use |
|------------------|-----------|-----|
| `Navy900`        | `#0E1C2F` | Icon background, dark theme background, text on amber |
| `Navy700`        | `#1C3555` | Shield fill, dark theme cards/surfaces, light theme headers |
| `Navy500`        | `#2C4C74` | Shield outline, secondary container on dark |
| `Navy600`        | `#254266` | Raised surfaces on dark (dialogs, menus): `surfaceContainerHigh` |
| `Amber500`       | `#F5A524` | Compass needle (north), primary action, connected highlight |
| `Amber700`       | `#C4841D` | Shaded needle facet, pressed state for amber |
| `Amber900`       | `#8A5A00` | Amber **text/icons on light backgrounds** (passes AA) |
| `Steel100`       | `#E8EEF5` | Needle (south), text on navy, light theme surface variant |
| `Steel200`       | `#DBE3EC` | Raised surfaces on light (dialogs, menus): `surfaceContainerHigh` |
| `Steel300`       | `#B6C4D6` | Shaded needle facet |
| `Steel400`       | `#9FB2C8` | Secondary text on dark |
| `Steel500`       | `#8A9DB5` | Borders of text fields and outlined buttons on dark (3:1 or more, dialogs included) |
| `Slate600`       | `#4A5A6E` | Secondary text and text field borders on light |
| `Mist50`         | `#F3F5F8` | Light theme background |
| `White`          | `#FFFFFF` | Light theme cards |

### Status colors (VPN state)

| State        | Dark theme | Light theme | Notes |
|--------------|-----------|-------------|-------|
| Connected    | `#2DD4BF` | `#0F766E`   | Teal = safe/protected |
| Connecting   | `#F5A524` | `#8A5A00`   | Amber, pulse animation |
| Disconnected | `#9FB2C8` | `#4A5A6E`   | Neutral, not red, because being off isn't an error |
| Error        | `#FFB4AB` | `#BA1A1A`   | Only for real failures |

Always pair a status color with a text label or icon. Don't rely on color alone.

### Contrast (checked)

- Amber `#F5A524` on Navy `#0E1C2F`: about **8.5:1** ✅
- Steel100 `#E8EEF5` on Navy `#0E1C2F`: about **14.8:1** ✅
- Steel400 `#9FB2C8` on Navy700 `#1C3555`: about **5.7:1** ✅
- Slate600 `#4A5A6E` on Mist50 `#F3F5F8`: about **6.4:1** ✅
- Amber900 `#8A5A00` on Mist50 `#F3F5F8`: about **5.4:1** ✅
- On raised surfaces (dialogs, menus), Navy600 and Steel200: Steel400 4.7:1, Amber500 5.0:1, ErrorDark 6.0:1; Slate600 5.4:1, Amber900 4.6:1, ErrorLight 5.0:1 ✅. Navy500 and Steel300 left these at 3.4 to 4.0:1, so they are no longer surfaces for text.
- ⚠️ Amber500 on light backgrounds is about 1.9:1 and **fails**. On light backgrounds, use it only as a filled container with Navy900 text on top, never as text or icon color.

---

## 3. Compose theme code

### `ui/theme/Color.kt`

```kotlin
package com.pathfinder.vpn.ui.theme

import androidx.compose.ui.graphics.Color

// Brand
val Navy900  = Color(0xFF0E1C2F)
val Navy700  = Color(0xFF1C3555)
val Navy500  = Color(0xFF2C4C74)
val Navy600  = Color(0xFF254266)
val Amber500 = Color(0xFFF5A524)
val Amber700 = Color(0xFFC4841D)
val Amber900 = Color(0xFF8A5A00)
val Steel100 = Color(0xFFE8EEF5)
val Steel200 = Color(0xFFDBE3EC)
val Steel300 = Color(0xFFB6C4D6)
val Steel400 = Color(0xFF9FB2C8)
val Slate600 = Color(0xFF4A5A6E)
val Mist50   = Color(0xFFF3F5F8)

// VPN status
val ConnectedDark     = Color(0xFF2DD4BF)
val ConnectedLight    = Color(0xFF0F766E)
val ConnectingDark    = Amber500
val ConnectingLight   = Amber900
val DisconnectedDark  = Steel400
val DisconnectedLight = Slate600
```

### `ui/theme/Theme.kt`

```kotlin
package com.pathfinder.vpn.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color

private val DarkColors = darkColorScheme(
    primary              = Amber500,
    onPrimary            = Navy900,
    primaryContainer     = Amber500,
    onPrimaryContainer   = Navy900,
    secondary            = Steel100,
    onSecondary          = Navy900,
    secondaryContainer   = Navy500,
    onSecondaryContainer = Steel100,
    tertiary             = ConnectedDark,
    onTertiary           = Navy900,
    background           = Navy900,
    onBackground         = Steel100,
    surface              = Navy900,
    onSurface            = Steel100,
    surfaceVariant       = Navy700,
    onSurfaceVariant     = Steel400,
    surfaceContainer     = Navy700,
    surfaceContainerHigh = Navy600,
    outline              = Steel500,   // text field and button borders need 3:1
    outlineVariant       = Navy700,
    error                = Color(0xFFFFB4AB),
    onError              = Color(0xFF690005),
)

private val LightColors = lightColorScheme(
    primary              = Amber900,   // text/icon-safe amber
    onPrimary            = Color.White,
    primaryContainer     = Amber500,   // the Connect button
    onPrimaryContainer   = Navy900,
    secondary            = Navy700,
    onSecondary          = Steel100,
    secondaryContainer   = Steel100,
    onSecondaryContainer = Navy900,
    tertiary             = ConnectedLight,
    onTertiary           = Color.White,
    background           = Mist50,
    onBackground         = Navy900,
    surface              = Color.White,
    onSurface            = Navy900,
    surfaceVariant       = Steel100,
    onSurfaceVariant     = Slate600,
    surfaceContainer     = Steel100,
    surfaceContainerHigh = Steel200,
    outline              = Slate600,
    outlineVariant       = Steel100,
    error                = Color(0xFFBA1A1A),
    onError              = Color.White,
)

@Immutable
data class VpnStatusColors(
    val connected: Color,
    val connecting: Color,
    val disconnected: Color,
)

val LocalVpnStatusColors = staticCompositionLocalOf {
    VpnStatusColors(ConnectedDark, ConnectingDark, DisconnectedDark)
}

@Composable
fun PathfinderTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    // Brand colors are fixed: do NOT enable dynamic (Material You) color.
    val colors = if (darkTheme) DarkColors else LightColors
    val status = if (darkTheme)
        VpnStatusColors(ConnectedDark, ConnectingDark, DisconnectedDark)
    else
        VpnStatusColors(ConnectedLight, ConnectingLight, DisconnectedLight)

    CompositionLocalProvider(LocalVpnStatusColors provides status) {
        MaterialTheme(
            colorScheme = colors,
            typography  = PathfinderTypography,
            shapes      = PathfinderShapes,
            content     = content,
        )
    }
}
```

**Dark theme is the main experience.** Design screens dark first, then check them in light.

---

## 4. Typography

- **Display / headline / title:** **Space Grotesk** (500, 700)
- **Body / label:** **Inter** (400, 500)

Load the fonts with downloadable Google Fonts (`androidx.compose.ui:ui-text-google-fonts`) or bundle the `.ttf` files in `res/font/`.

### `ui/theme/Type.kt`

```kotlin
package com.pathfinder.vpn.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.googlefonts.Font as GFont
import androidx.compose.ui.text.googlefonts.GoogleFont
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.pathfinder.vpn.R

private val provider = GoogleFont.Provider(
    providerAuthority = "com.google.android.gms.fonts",
    providerPackage   = "com.google.android.gms",
    certificates      = R.array.com_google_android_gms_fonts_certs,
)

val SpaceGrotesk = FontFamily(
    GFont(GoogleFont("Space Grotesk"), provider, FontWeight.Medium),
    GFont(GoogleFont("Space Grotesk"), provider, FontWeight.Bold),
)

val Inter = FontFamily(
    GFont(GoogleFont("Inter"), provider, FontWeight.Normal),
    GFont(GoogleFont("Inter"), provider, FontWeight.Medium),
)

val PathfinderTypography = Typography(
    displayLarge   = TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold,   fontSize = 57.sp, lineHeight = 64.sp, letterSpacing = (-0.02).em),
    displayMedium  = TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold,   fontSize = 45.sp, lineHeight = 52.sp, letterSpacing = (-0.02).em),
    displaySmall   = TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold,   fontSize = 36.sp, lineHeight = 44.sp, letterSpacing = (-0.01).em),
    headlineLarge  = TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold,   fontSize = 32.sp, lineHeight = 40.sp),
    headlineMedium = TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold,   fontSize = 28.sp, lineHeight = 36.sp),
    headlineSmall  = TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.Medium, fontSize = 24.sp, lineHeight = 32.sp),
    titleLarge     = TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.Medium, fontSize = 22.sp, lineHeight = 28.sp),
    titleMedium    = TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.01.em),
    titleSmall     = TextStyle(fontFamily = Inter,        fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge      = TextStyle(fontFamily = Inter,        fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium     = TextStyle(fontFamily = Inter,        fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall      = TextStyle(fontFamily = Inter,        fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge     = TextStyle(fontFamily = Inter,        fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.01.em),
    labelMedium    = TextStyle(fontFamily = Inter,        fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.04.em),
    labelSmall     = TextStyle(fontFamily = Inter,        fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 16.sp, letterSpacing = 0.05.em),
)
```

### Wordmark

- "**Pathfinder**": Space Grotesk Bold, letter spacing −0.027em, Navy900 on light or Steel100 on dark.
- "**VPN**" below it: Space Grotesk Medium at about 40% of the "Pathfinder" size, letter spacing +0.27em, all caps, Slate600 on light or Steel400 on dark.
- Lockup: the app icon on the left, then a gap of 25% of the icon height, then the two-line wordmark, centered vertically.

---

## 5. Shapes, spacing, elevation

### `ui/theme/Shape.kt`

```kotlin
package com.pathfinder.vpn.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

val PathfinderShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small      = RoundedCornerShape(10.dp),   // chips, text fields
    medium     = RoundedCornerShape(16.dp),   // cards, server rows
    large      = RoundedCornerShape(24.dp),   // bottom sheets, dialogs
    extraLarge = RoundedCornerShape(32.dp),
)
```

- **Buttons:** fully rounded pills (`CircleShape` / `RoundedCornerShape(50)`), minimum height 52dp.
- **Spacing:** 4dp grid. Use 16dp screen padding, 12dp between list items, 24dp between sections and 32dp above major headings.
- **Elevation:** keep it close to flat. Separate layers with tone (Navy900 → Navy700 → Navy500) instead of shadows. Only modals and bottom sheets get tonal elevation.
- **Touch targets:** at least 48dp.
- **Icons:** Material Symbols **Rounded**, outlined, 24dp, stroke weight 400. Don't use emoji in the UI.

---

## 6. Signature components

### Connect button (home screen hero)
- A large circle (about 200dp) in the middle of the home screen.
- **Disconnected:** Navy700 fill, 2dp Navy500 ring, the compass-needle glyph in Steel400, and the label "Tap to connect".
- **Connecting:** the ring becomes Amber500 and sweeps around (indeterminate arc, 1.2s loop). The needle rotates slowly, like a compass settling.
- **Connected:** Amber500 fill (`primaryContainer`), Navy900 needle glyph, a soft outer ring in `ConnectedDark` at 30% alpha, and the label "Protected".
- Under the button, show the status text in the matching status color, then the server name and location in `bodyMedium`.

### Server list rows
- `surfaceVariant` card, `medium` shape, 64dp tall.
- Left: flag or region glyph. Middle: city (`titleSmall`) and country (`bodySmall`, onSurfaceVariant). Right: latency in `labelMedium` and a chevron.
- Selected row: a 2dp Amber500 outline (light theme: Amber900).

### Top app bar
- Same color as the background, with no shadow. The title is the wordmark, or a screen title in `titleLarge`.

### Motion
- Standard easing: `FastOutSlowInEasing`, 250–350ms.
- The compass needle is the motion motif. Rotate it to show "searching" or "routing", and avoid generic spinners.

---

## 7. App icon (adaptive icon)

Artwork: a navy background, a navy-blue shield with an inner outline, and a two-tone compass needle (amber north, steel south) with a center hub.

### `res/mipmap-anydpi-v26/ic_launcher.xml` (and the same for `ic_launcher_round.xml`)

```xml
<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
```

### `res/values/ic_launcher_background.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <color name="ic_launcher_background">#0E1C2F</color>
</resources>
```

### `res/drawable/ic_launcher_foreground.xml`

The artwork was drawn in 1024-unit space. Here it's scaled into the 108dp adaptive canvas so the whole shield fits inside the 66dp safe zone.

```xml
<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <group
        android:scaleX="0.0824"
        android:scaleY="0.0824"
        android:translateX="11.81"
        android:translateY="11.65">
        <!-- Shield -->
        <path
            android:fillColor="#1C3555"
            android:pathData="M512,150 L800,262 V492 C800,682 676,818 512,878 C348,818 224,682 224,492 V262 Z" />
        <!-- Shield inner outline -->
        <path
            android:strokeColor="#2C4C74"
            android:strokeWidth="10"
            android:fillColor="#00000000"
            android:pathData="M512,196 L760,292 V494 C760,656 654,774 512,830 C370,774 264,656 264,494 V292 Z" />
        <!-- Needle north (amber) -->
        <path
            android:fillColor="#F5A524"
            android:pathData="M512,290 L590,520 L434,520 Z" />
        <path
            android:fillColor="#C4841D"
            android:pathData="M512,290 L590,520 L512,520 Z" />
        <!-- Needle south (steel) -->
        <path
            android:fillColor="#E8EEF5"
            android:pathData="M434,520 L512,750 L590,520 Z" />
        <path
            android:fillColor="#B6C4D6"
            android:pathData="M512,520 L512,750 L590,520 Z" />
        <!-- Hub -->
        <path
            android:fillColor="#0E1C2F"
            android:pathData="M486,520 a26,26 0 1,0 52,0 a26,26 0 1,0 -52,0 Z" />
        <path
            android:fillColor="#E8EEF5"
            android:pathData="M502,520 a10,10 0 1,0 20,0 a10,10 0 1,0 -20,0 Z" />
    </group>
</vector>
```

### `res/drawable/ic_launcher_monochrome.xml` (Android 13+ themed icons)

```xml
<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <group
        android:scaleX="0.0824"
        android:scaleY="0.0824"
        android:translateX="11.81"
        android:translateY="11.65">
        <path
            android:strokeColor="#FF000000"
            android:strokeWidth="44"
            android:strokeLineJoin="round"
            android:fillColor="#00000000"
            android:pathData="M512,172 L778,276 V492 C778,670 662,796 512,852 C362,796 246,670 246,492 V276 Z" />
        <path
            android:fillColor="#FF000000"
            android:pathData="M512,290 L590,520 L512,750 L434,520 Z" />
    </group>
</vector>
```

### Notification / status-bar icon (`ic_stat_vpn.xml`)
Use a white-only version: just the needle (`M12,3 L15.5,12 L12,21 L8.5,12 Z` in a 24×24 viewport). This shows up in the persistent "VPN connected" notification.

### Play Store icon
Export a 512×512 PNG with the full-bleed navy background. Play applies the corner mask itself, so don't pre-round the PNG.

---

## 8. Do / Don't

**Do**
- Keep amber for the main action and the "you're protected / on your way" moments.
- Use the compass needle as the recurring motif for loading, routing and server selection.
- Default to dark mode, and test light mode for contrast.

**Don't**
- Use gradients, glows, neon or glassmorphism.
- Use Material You dynamic color, because it would override the brand.
- Use red for "disconnected". Save red for real errors.
- Put amber text on light backgrounds (use `Amber900`).
- Stretch or recolor the icon, or add a drop shadow to it.
