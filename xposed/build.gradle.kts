plugins {
    id("com.android.library")
}

android {
    namespace = "dev.freezerx.xposed"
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
    api(project(":engine"))
    api(project(":kernel"))

    // Provided by LSPosed at runtime. Compile-only, like the app module, so the API is never
    // packaged into the APK.
    compileOnly("de.robv.android.xposed:api:82")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5:2.4.21")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // -Phookcheck="34=dir;37=dir" lets the hook-table check run against real system jars.
    systemProperty("hookcheck", project.findProperty("hookcheck") ?: "")
    systemProperty("hooksurvey", project.findProperty("hooksurvey") ?: "")
}
