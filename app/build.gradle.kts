plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

fun prop(name: String, default: String = ""): String =
    (project.findProperty(name) as String?)?.takeIf { it.isNotBlank() } ?: default

android {
    namespace = "com.spatialremoteassist.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.spatialremoteassist.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-poc"

        // ARCore phones and tablets are 64-bit ARM; this keeps the WebRTC libraries (and the APK) small.
        ndk { abiFilters += listOf("arm64-v8a") }

        buildConfigField("String", "DEVICE_MODE", "\"${prop("sra.deviceMode", "virtual")}\"")
        buildConfigField("String", "SMARTTHINGS_TOKEN", "\"${prop("sra.smartthingsToken")}\"")
        buildConfigField("String", "SMARTTHINGS_DEVICE_ID", "\"${prop("sra.deviceId")}\"")
        buildConfigField("String", "RELAY_URL", "\"${prop("sra.relayUrl")}\"")
    }

    // Two apps from one code base: the owner's app and the Samsung expert's app.
    flavorDimensions += "role"
    productFlavors {
        create("owner") {
            dimension = "role"
            resValue("string", "app_name", "BSG XR Assist")
            buildConfigField("boolean", "IS_EXPERT", "false")
        }
        create("expert") {
            dimension = "role"
            applicationIdSuffix = ".expert"
            resValue("string", "app_name", "BSG XR Expert")
            buildConfigField("boolean", "IS_EXPERT", "true")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.arcore)
    // Filament renders the 3D repair guidance. Its Java API uses no Kotlin; drop the newer
    // kotlin-stdlib it declares so it doesn't clash with this project's Kotlin.
    implementation(libs.filament.android) { exclude(group = "org.jetbrains.kotlin") }
    implementation(libs.filament.gltfio) { exclude(group = "org.jetbrains.kotlin") }
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.okhttp)
    implementation(libs.java.websocket)
    implementation(libs.webrtc)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(project(":relay"))
    testImplementation(libs.ktor.server.netty)
}

// Screenshot tests (Roborazzi) write PNGs to app/build/outputs/roborazzi when run with -Proborazzi.record=true.
tasks.withType<Test>().configureEach {
    systemProperty("roborazzi.test.record", project.findProperty("roborazzi.record")?.toString() ?: "false")
    maxHeapSize = "3g"
    // Robolectric downloads its Android runtime at test time; use Google's Maven Central mirror.
    systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
    systemProperty("robolectric.dependency.repo.id", "google-maven-central")
}
