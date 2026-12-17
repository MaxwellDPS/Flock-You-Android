package com.flockyou.di

import com.flockyou.scanner.flipper.FlipperDetectionIngest
import com.flockyou.scanner.flipper.FlipperDetectionSink
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Flipper detections go to the scanning service's detection processing. */
@Module
@InstallIn(SingletonComponent::class)
abstract class FlipperModule {
    @Binds
    @Singleton
    abstract fun bindFlipperDetectionSink(ingest: FlipperDetectionIngest): FlipperDetectionSink
}
