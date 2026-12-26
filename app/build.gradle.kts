plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.hyperfloat.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.hyperfloat.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 12
        versionName = "2.3.3-hyperos"

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        create("hyperfloat") {
            storeFile = file("hyperfloat-signing.jks")
            storePassword = "hyperfloat"
            keyAlias = "hyperfloat"
            keyPassword = "hyperfloat"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("hyperfloat")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("hyperfloat")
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

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            // Keep .so uncompressed & page-aligned inside APK so /system/priv-app loads cleanly without lib/ extraction
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL.2.1}"
        }
    }
}

tasks.register<Zip>("packageKernelSuModule") {
    group = "build"
    description = "Packages HyperFloat as a systemless KernelSU / Magisk / APatch /system/priv-app module ZIP"
    dependsOn("assembleDebug")

    archiveFileName.set("HyperFloat-KernelSU-Module.zip")
    destinationDirectory.set(layout.buildDirectory.dir("outputs/module"))

    from(rootProject.file("magisk-module")) {
        exclude("**/.DS_Store")
    }
    from(layout.buildDirectory.file("outputs/apk/debug/app-debug.apk")) {
        into("system/priv-app/HyperFloat")
        rename { "HyperFloat.apk" }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.dynamicanimation:dynamicanimation:1.0.0")
    implementation("androidx.dynamicanimation:dynamicanimation-ktx:1.0.0-alpha03")

    // Jetpack Compose (Material 3 + Extended Icons)
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Root (Magisk / KernelSU / APatch / SukiSU) — Priority #1 backend
    implementation("com.github.topjohnwu.libsu:core:6.0.0")
    implementation("com.github.topjohnwu.libsu:service:6.0.0")

    // Shizuku + HiddenApiBypass — Priority #2 fallback backend
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:4.3")

    // Embedded LSPosed / Xposed hook (compileOnly -> 0 bytes overhead when LSPosed not installed)
    compileOnly("de.robv.android.xposed:api:82")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
