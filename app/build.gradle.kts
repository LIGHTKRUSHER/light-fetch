plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.lightkrusher.fetch"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.lightkrusher.fetch"
        minSdk = 26
        targetSdk = 35
        versionCode = 10
        versionName = "1.0.9"

        vectorDrawables {
            useSupportLibrary = true
        }

        splits {
            abi {
                isEnable = true
                reset()
                include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
                isUniversalApk = true
            }
        }
    }

    val releaseKeystoreFile = project.findProperty("RELEASE_KEYSTORE")
        ?.toString()
        ?.let { project.file(it) }
        ?.takeIf { it.exists() }

    signingConfigs {
        if (releaseKeystoreFile != null) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = project.findProperty("RELEASE_KEYSTORE_PASSWORD")?.toString() ?: ""
                keyAlias = project.findProperty("RELEASE_KEY_ALIAS")?.toString() ?: ""
                keyPassword = project.findProperty("RELEASE_KEY_PASSWORD")?.toString() ?: ""
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            if (releaseKeystoreFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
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
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("io.coil-kt:coil:2.7.0")
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
}
