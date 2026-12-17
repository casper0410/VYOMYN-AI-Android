plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Only the explicitly listed, original production sources are compiled.
// No Room, KSP, Pro Studio, GemmaDirector or Studio dependency container.
val root = rootProject.projectDir
val mainPrefix = "com/vyomyn/ai/"
val sharedMain = tasks.register<Sync>("syncGhostMain") {
    into(layout.buildDirectory.dir("shared/ghostMain"))
    from(root.resolve("app/src/main/java")) {
        include(
            mainPrefix+"ghost/v1/**", mainPrefix+"ghost/api/**",
            mainPrefix+"ghost/edit/MontageContracts.kt", mainPrefix+"ghost/edit/ScanReview.kt",
            mainPrefix+"ghost/creative/GemmaCreativeModels.kt", mainPrefix+"ghost/creative/GemmaSelection.kt",
            mainPrefix+"ghost/sniper/SniperSync.kt", mainPrefix+"ghost/beat/BeatSync.kt", mainPrefix+"ghost/beat/Small0Frontend.kt",
            mainPrefix+"domain/model/ProjectDocument.kt", mainPrefix+"domain/editing/TimelineTimeMap.kt",
            mainPrefix+"core/performance/ResourcePolicyManager.kt", mainPrefix+"core/performance/MediaStorageReserve.kt",
            mainPrefix+"data/storage/ProjectStorageManager.kt",
            mainPrefix+"media/audio/StreamingPcm.kt",mainPrefix+"media/audio/VyomynMultiTrackAudioMixer.kt",
            mainPrefix+"media/audio/MontageAudioPolicy.kt",
            mainPrefix+"media/export/ExportCancellationToken.kt",mainPrefix+"media/export/ExportOutputValidator.kt",
            mainPrefix+"media/export/OutputPacing.kt",
            mainPrefix+"feature/autostudio/RegionPreview.kt"
        )
    }
    from(root.resolve("app/src/debug/java")) {
        include(
            mainPrefix+"ghost/CounterNet.kt",mainPrefix+"ghost/CounterPixels.kt",mainPrefix+"ghost/PovGuard.kt",
            mainPrefix+"ghost/ReplayDecoder.kt",mainPrefix+"ghost/V1*.kt",
            mainPrefix+"feature/diagnostics/V1ScanPanel.kt"
        )
    }
}
val sharedUnit = tasks.register<Sync>("syncGhostUnitTests") {
    into(layout.buildDirectory.dir("shared/ghostUnit"))
    from(root.resolve("app/src/test/java")) { include(mainPrefix+"ghost/v1/**") }
}
val sharedNative = tasks.register<Sync>("syncGhostNativeTests") {
    into(layout.buildDirectory.dir("shared/ghostNative"))
    from(root.resolve("app/src/androidTest/java")) { include(mainPrefix+"ghost/v1/**") }
}

android {
    namespace = "com.vyomyn.ai"
    compileSdk = 36
    defaultConfig {
        // Same diagnostics package permits in-place profile preservation if the
        // Android signing certificate matches. The normal Studio ID is separate.
        applicationId = "com.aistudio.vyomynai.vymnkr.diagnostics"
        minSdk = 29
        targetSdk = 36
        versionCode = 5
        versionName = "1.0.0-ghost-lite"
        buildConfigField("boolean", "DEVICE_DIAGNOSTICS", "true")
        val buildSha = providers.environmentVariable("GITHUB_SHA").orNull?.takeIf { it.matches(Regex("[a-f0-9]{40}")) } ?: "local"
        buildConfigField("String","DIAGNOSTIC_BUILD_SHA","\"$buildSha\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    providers.environmentVariable("VYOMYN_DEBUG_KEYSTORE").orNull?.let { location ->
        signingConfigs.getByName("debug") {
            val keyFile=file(location).canonicalFile
            require(keyFile.isFile && !keyFile.toPath().startsWith(rootDir.canonicalFile.toPath()))
            storeFile=keyFile
            storePassword=providers.environmentVariable("VYOMYN_DEBUG_STORE_PASSWORD").get()
            keyAlias=providers.environmentVariable("VYOMYN_DEBUG_KEY_ALIAS").get()
            keyPassword=providers.environmentVariable("VYOMYN_DEBUG_KEY_PASSWORD").get()
        }
    }
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a","x86_64")
            isUniversalApk = false
        }
    }
    compileOptions {
        sourceCompatibility=JavaVersion.VERSION_17
        targetCompatibility=JavaVersion.VERSION_17
    }
    buildFeatures { compose=true; buildConfig=true }
    sourceSets {
        getByName("main").kotlin.srcDir(layout.buildDirectory.dir("shared/ghostMain"))
        getByName("main").assets.srcDir(root.resolve("app/src/debug/assets"))
        getByName("test").kotlin.srcDir(layout.buildDirectory.dir("shared/ghostUnit"))
        getByName("test").resources.srcDir(root.resolve("app/src/test/resources"))
        getByName("androidTest").kotlin.srcDir(layout.buildDirectory.dir("shared/ghostNative"))
        getByName("androidTest").assets.srcDir(root.resolve("app/src/androidTest/assets"))
    }
}
// Declare generated source dependencies explicitly, including Android test compilation.
tasks.configureEach {
    if(name.startsWith("compile") && (name.endsWith("Kotlin") || name.endsWith("JavaWithJavac"))) {
        dependsOn(sharedMain)
        if(name.contains("UnitTest")) dependsOn(sharedUnit)
        if(name.contains("AndroidTest")) dependsOn(sharedNative)
    }
}
dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation("org.opencv:opencv:4.12.0")
    implementation("com.google.ai.edge.litert:litert:2.4.1")
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation("androidx.test:runner:1.7.0")
}
