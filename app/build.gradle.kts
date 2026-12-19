plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.skydive.fold"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.skydive.fold"
        minSdk = 29
        targetSdk = 36
        versionCode = 3
        versionName = "4.0.0-webrtc"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
        ndk {
            // Keep APK compact for Samsung Galaxy Z Fold 7 (64-bit ARM Snapdragon)
            abiFilters += listOf("arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DGGML_NATIVE=OFF",
                    "-DGGML_OPENMP=OFF",
                    "-DGGML_LLAMAFILE=OFF",
                    "-DLLAMA_OPENSSL=OFF",
                    "-DLLAMA_BUILD_COMMON=OFF",
                    "-DLLAMA_BUILD_TOOLS=OFF",
                    "-DLLAMA_BUILD_EXAMPLES=OFF",
                    "-DLLAMA_BUILD_TESTS=OFF",
                    "-DLLAMA_BUILD_SERVER=OFF"
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    androidResources {
        noCompress += listOf("onnx")
    }

    val releaseStoreFile = (project.findProperty("SKYDRIVE_RELEASE_STORE_FILE") as String?)
        ?: System.getenv("SKYDRIVE_RELEASE_STORE_FILE")
    val releaseStorePassword = (project.findProperty("SKYDRIVE_RELEASE_STORE_PASSWORD") as String?)
        ?: System.getenv("SKYDRIVE_RELEASE_STORE_PASSWORD")
    val releaseKeyAlias = (project.findProperty("SKYDRIVE_RELEASE_KEY_ALIAS") as String?)
        ?: System.getenv("SKYDRIVE_RELEASE_KEY_ALIAS")
    val releaseKeyPassword = (project.findProperty("SKYDRIVE_RELEASE_KEY_PASSWORD") as String?)
        ?: System.getenv("SKYDRIVE_RELEASE_KEY_PASSWORD")
    val hasReleaseSigning = !releaseStoreFile.isNullOrBlank() &&
        !releaseStorePassword.isNullOrBlank() &&
        !releaseKeyAlias.isNullOrBlank() &&
        !releaseKeyPassword.isNullOrBlank()

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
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
        buildConfig = true
        aidl = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            pickFirsts += listOf("**/libc++_shared.so")
        }
    }
}

val fetchLlamaCpp = tasks.register<Exec>("fetchLlamaCpp") {
    workingDir = rootProject.projectDir
    commandLine("bash", "scripts/fetch-llama-cpp.sh")
    outputs.file(rootProject.file("third_party/llama.cpp/include/llama.h"))
}

tasks.configureEach {
    if (name == "preBuild" || name.startsWith("configureCMake") || name.startsWith("buildCMake")) {
        dependsOn(fetchLlamaCpp)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.savedstate:savedstate-ktx:1.2.1")

    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")

    // Foldable posture & dynamic WindowMetrics (Samsung Galaxy Z Fold 7)
    implementation("androidx.window:window:1.3.0")

    // Coroutines & Networking & Serialization
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Native WebRTC (Opus duplex audio with HW AEC + RTP screen video track + "events" DataChannel)
    implementation("io.github.webrtc-sdk:android:150.7871.10")

    // Offline neural Keyword Spotting (Sherpa-ONNX v2.0.4: zero-AudioFocus continuous "Hey Sky"!)
    implementation(files("libs/sherpa-onnx-2.0.4.aar"))

    // Optional Shizuku privileged shell UserService (zero-root 0-throttle screencap, WebView/Game input & direct OS control)
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // Unit testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
