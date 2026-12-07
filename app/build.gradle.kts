plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val previewCode = providers.environmentVariable("NOMA_PREVIEW_VERSION_CODE")
    .map { it.toInt().also { code -> require(code in 3..2_100_000_000) } }
val previewKey = providers.environmentVariable("NOMA_PREVIEW_KEYSTORE")

android {
    namespace = "dev.juuri.noma"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.juuri.noma"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (previewKey.isPresent) create("nomaPreview") {
            storeFile = file(previewKey.get())
            storePassword = providers.environmentVariable("NOMA_PREVIEW_STORE_PASSWORD").get()
            keyAlias = providers.environmentVariable("NOMA_PREVIEW_KEY_ALIAS").get()
            keyPassword = providers.environmentVariable("NOMA_PREVIEW_KEY_PASSWORD").get()
        }
    }

    buildTypes {
        debug {
            // CI-generated debug keys are ephemeral. Install this preview alongside
            // the stable package rather than risking note loss on a signature mismatch.
            applicationIdSuffix = ".designpreview"
            versionNameSuffix = "-preview"
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        create("preview") {
            initWith(getByName("release"))
            // Existing CI previews used a different, ephemeral key. Never replace them.
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
            signingConfig = signingConfigs.findByName("nomaPreview")
            matchingFallbacks += "release"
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
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

androidComponents.onVariants(androidComponents.selector().withBuildType("preview")) { variant ->
    variant.outputs.forEach { output ->
        output.versionCode.set(previewCode.orElse(3))
    }
}

kotlin.compilerOptions {
    jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.12.00")
    implementation(composeBom)
    implementation("com.swmansion.enriched.markdown:compose:0.3.0")
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

