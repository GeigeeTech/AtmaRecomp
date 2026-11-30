plugins {
    id("com.android.application")
}

android {
    namespace = "com.ff6recomp"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.ff6recomp"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.0.1-a0"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // SDL2's Android glue (SDLActivity and friends), from the pinned checkout (tools/setup.ps1)
    sourceSets["main"].java.srcDir("../../external/SDL2/android-project/app/src/main/java")

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // .7z mod archives (Atma Weapon's format): Apache Commons Compress (Apache-2.0) with XZ for
    // Java (public domain) for LZMA/LZMA2
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
}
