import java.util.Properties

// AGP 9 applies the Kotlin Android plugin itself; it is not declared here.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val signingProps = Properties().apply {
    val f = rootProject.file("signing/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "dev.freezerx.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "dev.freezerx.app"
        minSdk = 31
        targetSdk = 36
        versionCode = 211
        versionName = "2.1.1-beta.1"
    }

    val envKeystorePath = providers.environmentVariable("FREEZERX_KEYSTORE_PATH").orNull
    val envKeystorePass = providers.environmentVariable("FREEZERX_KEYSTORE_PASS").orNull
    val envKeyAlias = providers.environmentVariable("FREEZERX_KEY_ALIAS").orNull
    val envKeyPass = providers.environmentVariable("FREEZERX_KEY_PASS").orNull
    val hasEnvSigning = !envKeystorePath.isNullOrBlank() &&
        !envKeystorePass.isNullOrBlank() &&
        !envKeyAlias.isNullOrBlank() &&
        !envKeyPass.isNullOrBlank()

    signingConfigs {
        if (hasEnvSigning) {
            create("release") {
                storeFile = file(envKeystorePath!!)
                storePassword = envKeystorePass
                keyAlias = envKeyAlias
                keyPassword = envKeyPass
            }
        } else if (signingProps.isNotEmpty()) {
            create("release") {
                storeFile = file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":common"))
    implementation(project(":engine"))
    implementation(project(":xposed"))
    implementation(project(":kernel"))

    // Kyant0 AndroidLiquidGlass (Backdrop 2.0.2) + Continuous Rounded Corners (Capsule)
    implementation("io.github.kyant0:backdrop:2.0.2")
    implementation("io.github.kyant0:capsule:2.1.4")

    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.core:core-ktx:1.19.1")

    compileOnly("de.robv.android.xposed:api:82")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
