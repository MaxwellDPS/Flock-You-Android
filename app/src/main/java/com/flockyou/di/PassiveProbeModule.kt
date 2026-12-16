package com.flockyou.di

import com.flockyou.scanner.probes.passive.DetectionRepositoryHitSource
import com.flockyou.scanner.probes.passive.FlipperPassiveProbeLink
import com.flockyou.scanner.probes.passive.PassiveProbeLink
import com.flockyou.scanner.probes.passive.PhoneDetectionHitSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Bindings of the passive probe engine's two collaborators. */
@Module
@InstallIn(SingletonComponent::class)
abstract class PassiveProbeModule {

    @Binds
    abstract fun bindPassiveProbeLink(link: FlipperPassiveProbeLink): PassiveProbeLink

    @Binds
    abstract fun bindPhoneDetectionHitSource(source: DetectionRepositoryHitSource): PhoneDetectionHitSource
}
