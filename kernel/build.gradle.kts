plugins {
    id("com.android.library")
}

android {
    namespace = "dev.freezerx.kernel"
    compileSdk = 36

    defaultConfig {
        minSdk = 31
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
    api(project(":common"))

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5:2.4.21")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
