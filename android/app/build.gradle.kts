import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val rootVersionProps = Properties().apply {
    val file = rootProject.file("../version.properties")
    check(file.exists()) { "Missing authoritative version.properties at ${file.absolutePath}" }
    file.inputStream().use { load(it) }
}

val orbitVersionName: String = rootVersionProps.getProperty("VERSION_NAME")
val orbitVersionCode: Int = rootVersionProps.getProperty("VERSION_CODE").toInt()
val orbitContractVersion: Int = rootVersionProps.getProperty("UNIFFI_CONTRACT_VERSION").toInt()
val orbitMinSdk: Int = rootVersionProps.getProperty("MIN_SDK").toInt()
val orbitTargetSdk: Int = rootVersionProps.getProperty("TARGET_SDK").toInt()
val orbitCompileSdk: Int = rootVersionProps.getProperty("COMPILE_SDK").toInt()

android {
    namespace = "com.orbitdesk.app"
    compileSdk = orbitCompileSdk

    defaultConfig {
        applicationId = "com.orbitdesk.app"
        minSdk = orbitMinSdk
        targetSdk = orbitTargetSdk
        versionCode = orbitVersionCode
        versionName = orbitVersionName

        ndk {
            // ARM64 release first per approved OrbitDesk architecture.
            abiFilters += listOf("arm64-v8a")
        }

        buildConfigField("int", "UNIFFI_CONTRACT_VERSION", "$orbitContractVersion")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            // Required for Android 15+ 16KB page-size alignment with uncompressed aligned .so libs.
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:database"))
    implementation(project(":core:design"))
    implementation(project(":core:rustbridge"))
    implementation(project(":core:security"))
    implementation(project(":platform:biometrics"))
    implementation(project(":platform:webview"))
    implementation(project(":feature:providers"))
    implementation(project(":feature:execution"))
    implementation(project(":feature:collaboration"))
    implementation(project(":feature:files"))
    implementation(project(":feature:meetings"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.fragment.ktx)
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

    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
