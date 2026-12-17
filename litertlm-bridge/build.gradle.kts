/*
 * Java-only bridge to Google's LiteRT-LM runtime (on-device LLM, .litertlm model files).
 *
 * Why a separate module, and why Java:
 *  - LiteRT-LM is a Kotlin library that moves to new Kotlin metadata quickly (2.4.0 in 0.19.1,
 *    the newest this project's Kotlin 2.3 compiler reads). Java does not read Kotlin metadata,
 *    so the bridge keeps compiling when the library gets ahead of the project's Kotlin again.
 *  - The dependency is `implementation` here, so the library's classes reach :app at runtime
 *    only and never sit on :app's Kotlin compile classpath. Its kotlin-stdlib (2.4.0) does
 *    reach that classpath through version alignment, which is why 0.17+ needs Kotlin 2.3+.
 *  - Its class files are Java 21 (major version 65), so this module needs JDK 21 to build.
 *
 * Version: 0.19.1 is the oldest release that loads the Gemma 4 .litertlm files (0.16.1, 0.17.1
 * and 0.18.1 fail in engine creation; checked with the desktop build of the same runtime) and
 * the newest that builds here: 0.20.x ships Java 25 class files (major version 69), which
 * this AGP's dexer cannot read. Raise it together with AGP, and re-pin the Gemma 4 download
 * revisions in app/build.gradle.kts to files that the new runtime loads.
 *
 * Privacy: the library declares no permissions, its classes reference no java.net API and the
 * native library imports no socket functions (checked for 0.19.1). Inference is local.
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
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.19.1")
}
