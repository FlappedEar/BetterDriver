// Session analysis screens (Phase 3, FBBD-102): laps, theoretical best and lap comparison by
// distance, drawn from the pure Kotlin :analysis results.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

android {
    namespace = "com.flappedear.betterdriver.feature.analysis"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    testOptions {
        // The screen layout tests (Robolectric) need the fonts and other resources.
        unitTests.isIncludeAndroidResources = true
    }
    sourceSets {
        // Layout checks shared by the screen tests (FBBD-40).
        getByName("test").java.srcDir("../core-ui/src/layoutTest/kotlin")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core-ui"))
    api(project(":analysis"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    // Every lap's pass through a corner on video (FBBD-153).
    implementation(libs.androidx.media3.exoplayer)
    // The perfect lap's video is drawn and encoded off the main thread (FBBD-308).
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.compose.ui.test.junit4)
}

// Screenshot goldens (FBBD-62, FBBD-518), recorded in CI by screenshots.yml and verified by ci.yml.
roborazzi {
    outputDir.set(file("src/test/screenshots"))
}

// The debug and release unit tests share that folder: run them one after the other, as feature-track does.
tasks.matching { it.name == "testReleaseUnitTest" }.configureEach {
    mustRunAfter(tasks.matching { it.name == "testDebugUnitTest" || it.name == "finalizeTestRoborazziDebug" })
}
