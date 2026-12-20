import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun configString(key: String, defaultValue: String = ""): String {
    val raw = project.findProperty(key)?.toString()
        ?: localProps.getProperty(key)
        ?: defaultValue
    return "\"${raw.replace("\\", "\\\\").replace("\"", "\\\"")}\""
}

android {
    namespace = "com.songly.music"
    compileSdk = 36

    val releaseStorePath = keystoreProps.getProperty("storeFile")
    val hasReleaseKeystore = !releaseStorePath.isNullOrBlank() && rootProject.file(releaseStorePath).exists()

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(releaseStorePath!!)
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    defaultConfig {
        applicationId = "com.songly.music"
        minSdk = 26
        targetSdk = 36
        versionCode = 7
        versionName = "1.0.5"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "UPDATE_MANIFEST_URL", configString("UPDATE_MANIFEST_URL"))
        buildConfigField(
            "String",
            "TELEMETRY_ENDPOINT",
            configString("TELEMETRY_ENDPOINT", "https://applix-store.pages.dev/api/analytics/event")
        )
        buildConfigField("String", "FEEDBACK_URL", configString("FEEDBACK_URL"))
        buildConfigField(
            "String",
            "CLOUD_FEEDBACK_URL",
            configString("CLOUD_FEEDBACK_URL", "https://applix-store.pages.dev/api/feedback")
        )
        buildConfigField(
            "String",
            "HANDLE_API_BASE_URL",
            configString("HANDLE_API_BASE_URL", "https://applix-store.pages.dev/api")
        )
        buildConfigField(
            "String",
            "REMOTE_CONFIG_URL",
            configString("REMOTE_CONFIG_URL", "https://applix-store.pages.dev/api/config?app=songly")
        )
        buildConfigField(
            "String",
            "SYNC_RELAY_WSS_URL",
            configString("SYNC_RELAY_WSS_URL", "wss://songly-sync-relay.cinesync-party-worker.workers.dev")
        )
        buildConfigField("String", "DISCORD_APPLICATION_ID", configString("SONGLY_DISCORD_APP_ID"))
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            applicationIdSuffix = ".debug"
            isDebuggable = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    kotlinOptions {
        jvmTarget = "21"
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

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:network"))
    implementation(project(":core:database"))
    implementation(project(":core:ui"))
    implementation(project(":source:api"))
    implementation(project(":source:local"))
    implementation(project(":source:innertube"))
    implementation(project(":source:extra"))
    implementation(project(":lyrics"))
    implementation(project(":playback"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)
    implementation(libs.timber)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
