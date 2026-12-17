/*
 * Java-only bridge to Google's LiteRT-LM runtime (on-device LLM, .litertlm model files).
 *
 * Why a separate module, and why Java:
 *  - LiteRT-LM is a Kotlin library whose metadata (2.3.0 in 0.16.1) is newer than the Kotlin
 *    compiler this project uses (2.1.0 reads up to 2.2). Kotlin code that references it does not
 *    compile. Java does not read Kotlin metadata.
 *  - The dependency is `implementation` here, so it reaches :app at runtime only and never sits
 *    on :app's Kotlin compile classpath.
 *  - Its class files are Java 21 (major version 65), so this module needs JDK 21 to build.
 *
 * Version: 0.16.1 is the newest release that builds here. 0.17.0+ ships Kotlin 2.4 metadata and
 * kotlin-stdlib 2.4; 0.20.x ships Java 25 class files, which this AGP's dexer cannot read.
 * Raise it together with the Kotlin and AGP versions.
 *
 * Privacy: the library declares no permissions and the native library contains no network code
 * (checked for 0.16.1). Inference is local.
 */
plugins {
    id("com.android.library")
}

android {
    namespace = "com.flockyou.litertlm"
    compileSdk = 34

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // https://maven.google.com/web/index.html#com.google.ai.edge.litertlm:litertlm-android
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.16.1")
}
