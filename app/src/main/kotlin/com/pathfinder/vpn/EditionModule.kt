package com.pathfinder.vpn

import com.pathfinder.vpn.core.model.VpnEdition
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
object EditionModule {
    @Provides
    fun edition(): VpnEdition = when (BuildConfig.BUILD_TYPE) {
        "debug", "release" -> VpnEdition.STANDARD
        "enterprise" -> VpnEdition.ENTERPRISE_PILOT
        else -> error("Missing VPN policy for this build type")
    }
}
