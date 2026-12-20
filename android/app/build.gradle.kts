plugins {
    id("com.android.application")
}

// The APK is named after the app: AtmaRecomp-debug.apk, AtmaRecomp-release.apk.
base.archivesName.set(rootProject.name)

val desktopLift = providers.gradleProperty("ff6DesktopLift").isPresent
val installedAppId = providers.gradleProperty("atmaApplicationId")
val deviceKit = file("../../build/device-kit")
// Atma Weapon 2026.2.2's preview pictures, from the release (tools/prepare_atma_previews.py)
val atmaPreviews = file("../../build/atma-previews")

android {
    namespace = "com.ff6recomp"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = installedAppId.getOrElse("com.ff6recomp")
        minSdk = 29
        targetSdk = 36
        versionCode = 19
        versionName = "0.5.3"
        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild.cmake {
            arguments += "-DFF6_DESKTOP_LIFT=${if (desktopLift) "ON" else "OFF"}"
            targets += if (desktopLift) listOf("ff6recomp", "SDL2", "ff6game") else listOf("ff6recomp", "SDL2")
        }
    }

    // SDL2's Android glue (SDLActivity and friends), from the pinned checkout (tools/setup.ps1)
    sourceSets["main"].java.srcDir("../../external/SDL2/android-project/app/src/main/java")
    sourceSets["main"].assets.srcDir(atmaPreviews.resolve("assets"))
    if (!desktopLift) {
        sourceSets["main"].jniLibs.srcDir(deviceKit.resolve("jniLibs"))
        sourceSets["main"].assets.srcDir(deviceKit.resolve("assets"))
    }
    packaging.jniLibs {
        useLegacyPackaging = true      // run Python and LLVM from Android's executable native library directory
        keepDebugSymbols += listOf("**/libllvm.so", "**/libpyrun.so", "**/libpython3.14.so", "**/libcapstone.so")
    }
    packaging.resources.excludes += setOf("META-INF/INDEX.LIST", "META-INF/DEPENDENCIES", "META-INF/io.netty.versions.properties")
    androidResources.noCompress += listOf("zip", "bin")      // previews.bin: each picture is read in place

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed here with the debug key only so the APK is complete; signReleaseApk (below)
            // then signs it with the release key and the rotation proof from the debug key.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

if (!desktopLift) {
    val checkDeviceKit by tasks.registering {
        doLast {
            check(deviceKit.resolve("assets/ff6-device-kit.zip").isFile &&
                  deviceKit.resolve("assets/ff6-device-kit.version").isFile) {
                "Run python tools/prepare_device_kit.py from the repository root before building the APK."
            }
        }
    }
    tasks.named("preBuild").configure { dependsOn(checkDeviceKit) }
}

val checkAtmaPreviews by tasks.registering {
    doLast {
        check(atmaPreviews.resolve("assets/atma/previews.bin").isFile) {
            "Run python tools/prepare_atma_previews.py from the repository root before building the APK."
        }
    }
}
tasks.named("preBuild").configure { dependsOn(checkAtmaPreviews) }

// Every release APK is signed with AtmaRecomp's release key (tools/sign_release.ps1), with the
// APK Signature Scheme v3 proof of rotation from the debug key that signed 0.5.0 and older, so
// those installs update in place. Without the key the build fails and the APK is deleted;
// -PatmaDebugSignedRelease keeps a debug-signed release APK for local tests only.
val debugSignedRelease = providers.gradleProperty("atmaDebugSignedRelease").isPresent
val signReleaseApk by tasks.registering(Exec::class) {
    val apk = layout.buildDirectory.file("outputs/apk/release/${rootProject.name}-release.apk")
    val apksigner = android.sdkDirectory.resolve("build-tools/${android.buildToolsVersion}/apksigner.bat")
    commandLine("powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
        "-File", rootProject.file("../tools/sign_release.ps1").path, apk.get().asFile.path, apksigner.path)
}
afterEvaluate {
    tasks.named("assembleRelease").configure { if (!debugSignedRelease) finalizedBy(signReleaseApk) }
}

dependencies {
    // .7z mod archives (Atma Weapon's format): Apache Commons Compress (Apache-2.0) with XZ for
    // Java (public domain) for LZMA/LZMA2
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
    // Steam sessions and content use Valve's servers. ZXing renders the QR locally.
    implementation("in.dragonbra:javasteam:1.8.0")
    implementation("com.google.protobuf:protobuf-java:4.31.1")
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("com.google.zxing:core:3.5.3")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("com.github.luben:zstd-jni:1.5.7-4@aar")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.10.2")
}
