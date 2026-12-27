import java.util.Properties

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

// Single source of truth for the NDK, CMake, ABIs and native source versions, shared with native/build-android-deps.sh.
val nativeVersions = Properties().apply { file("native/versions.properties").inputStream().use { load(it) } }
val supportedAbis: List<String> = nativeVersions.getProperty("abis").split(',').map { it.trim() }

// Prebuilt static libraries are large and git-ignored; point several worktrees at one copy with -Pridehud.valhalla.prebuiltDir or RIDEHUD_VALHALLA_PREBUILT_DIR.
val prebuiltDir: File = (providers.gradleProperty("ridehud.valhalla.prebuiltDir").orNull ?: System.getenv("RIDEHUD_VALHALLA_PREBUILT_DIR"))
    ?.let { file(it) }
    ?: file("native/prebuilt")
val prebuiltAbis: List<String> = supportedAbis.filter { File(prebuiltDir, "$it/lib/libvalhalla.a").isFile }

// auto: build the JNI library when prebuilts exist; off: Kotlin only; required: fail without every ABI (release and CI builds).
val nativeMode: String = providers.gradleProperty("ridehud.valhalla.native").orNull ?: "auto"
val buildNative: Boolean = when (nativeMode) {
    "off" -> false
    "required" -> {
        val missing = supportedAbis - prebuiltAbis.toSet()
        check(missing.isEmpty()) {
            "ridehud.valhalla.native=required but $prebuiltDir has no Valhalla prebuilts for $missing; run ./gradlew :offline-valhalla:buildValhallaPrebuilts"
        }
        true
    }
    "auto" -> prebuiltAbis.isNotEmpty()
    else -> error("ridehud.valhalla.native must be auto, off or required, not '$nativeMode'")
}

android {
    namespace = "net.techbuz.ridehud.offline.valhalla"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    ndkVersion = nativeVersions.getProperty("ndkVersion")

    defaultConfig {
        minSdk = nativeVersions.getProperty("androidPlatform").toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
        if (buildNative) {
            ndk {
                abiFilters += prebuiltAbis
            }
            externalNativeBuild {
                cmake {
                    arguments += listOf(
                        "-DRIDEHUD_VALHALLA_PREBUILT_DIR=${prebuiltDir.absolutePath}",
                        "-DANDROID_STL=c++_static",
                        "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
                    )
                }
            }
        }
    }

    if (buildNative) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = nativeVersions.getProperty("cmakeVersion")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    api(libs.androidx.sqlite)
    implementation(libs.androidx.sqlite.bundled)
    // zstd-jni publishes its Android build as a separate .aar next to the desktop .jar.
    implementation(libs.zstd.jni) {
        artifact {
            name = "zstd-jni"
            type = "aar"
        }
    }

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.sqlite.bundled.jvm)
    testImplementation(libs.zstd.jni)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}

val sdkDir: Provider<String> = providers.environmentVariable("ANDROID_HOME")
    .orElse(providers.environmentVariable("ANDROID_SDK_ROOT"))
    .orElse(androidComponents.sdkComponents.sdkDirectory.map { it.asFile.absolutePath })

tasks.register<Exec>("buildValhallaPrebuilts") {
    group = "offline valhalla"
    description = "Cross-compiles Valhalla, protobuf-lite and Boost headers for every ABI into the prebuilt directory."
    commandLine(file("native/build-android-deps.sh").absolutePath)
    environment("RIDEHUD_VALHALLA_PREBUILT_DIR", prebuiltDir.absolutePath)
    doFirst { environment("ANDROID_HOME", sdkDir.get()) }
}

tasks.register<Exec>("checkNative16KbAlignment") {
    group = "verification"
    description = "Fails unless every .so in the release AAR has 16 KB aligned PT_LOAD segments."
    dependsOn("bundleReleaseAar")
    val aar = layout.buildDirectory.file("outputs/aar/offline-valhalla-release.aar")
    inputs.file(aar)
    commandLine(file("native/check-16kb-alignment.sh").absolutePath)
    doFirst {
        environment("ANDROID_HOME", sdkDir.get())
        args(aar.get().asFile.absolutePath)
    }
}
