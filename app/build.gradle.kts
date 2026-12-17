plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val ghostBeatThis = providers.gradleProperty("ghostBeatThis").map { it.toBooleanStrict() }.orElse(false).get()

val deviceDiagnostics = providers.gradleProperty("vyomynDiagnostics").map { it.toBooleanStrict() }.orElse(false).get()

android {
    namespace = "com.vyomyn.ai"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.aistudio.vyomynai.vymnkr"
        minSdk = 29
        targetSdk = 36
        versionCode = 4
        versionName = "1.0.0-alpha.4"
        buildConfigField("boolean", "DEVICE_DIAGNOSTICS", deviceDiagnostics.toString())
        val buildSha = providers.environmentVariable("GITHUB_SHA").orNull?.takeIf { it.matches(Regex("[a-f0-9]{40}")) } ?: "local"
        buildConfigField("String", "DIAGNOSTIC_BUILD_SHA", "\"$buildSha\"")
        manifestPlaceholders["vyomynAppLabel"] = if (deviceDiagnostics) "VYOMYN Diagnostics" else "@string/app_name"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Opt-in persistent developer keystore. Never expose signing secrets to PR jobs.
    providers.environmentVariable("VYOMYN_DEBUG_KEYSTORE").orNull?.let { location ->
        signingConfigs.getByName("debug") {
            val keyFile = file(location).canonicalFile
            require(keyFile.isFile && !keyFile.toPath().startsWith(rootDir.canonicalFile.toPath())) {
                "Use an existing debug keystore outside the checkout"
            }
            storeFile = keyFile
            storePassword = providers.environmentVariable("VYOMYN_DEBUG_STORE_PASSWORD").get()
            keyAlias = providers.environmentVariable("VYOMYN_DEBUG_KEY_ALIAS").get()
            keyPassword = providers.environmentVariable("VYOMYN_DEBUG_KEY_PASSWORD").get()
        }
    }

    buildTypes {
        debug {
            if (deviceDiagnostics) {
                applicationIdSuffix = ".diagnostics"
                versionNameSuffix = "-diagnostics"
            }
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets {
        getByName("main").kotlin.srcDir(if (ghostBeatThis) "src/beatThis/java" else "src/beatDspOnly/java")
        if (ghostBeatThis) getByName("main").assets.srcDir("src/beatThis/assets")
        getByName("test").assets.srcDir("$projectDir/schemas")
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                val explicitM2 = (findProperty("robolectric.localM2") as? String)
                    ?: System.getenv("ROBOLECTRIC_LOCAL_M2")
                if (explicitM2.isNullOrBlank() && System.getenv("GITHUB_ACTIONS") == "true") {
                    test.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
                }
                if (!explicitM2.isNullOrBlank()) {
                    val m2Dir = file(explicitM2)
                    if (m2Dir.exists()) {
                        test.systemProperty("robolectric.dependency.repo.url", m2Dir.toURI().toString())
                        test.systemProperty("robolectric.dependency.repo.id", "local-m2")
                    }
                }
            }
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    if (ghostBeatThis) implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.1")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.datastore.preferences)
    // implementation(libs.androidx.work.runtime.ktx) // Unused: background export uses ExportForegroundService + Room ProcessingJobEntity
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.effect)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.common)

    testImplementation(libs.junit)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.room.testing)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)

    androidTestImplementation(libs.androidx.junit)
    // Native optical-flow qualification only; not packaged into the Studio application.
    debugImplementation("org.opencv:opencv:4.12.0")
    androidTestImplementation("org.opencv:opencv:4.12.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    debugImplementation("com.google.ai.edge.litert:litert:2.4.1")
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
