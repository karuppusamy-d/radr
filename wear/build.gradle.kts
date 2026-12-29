plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    sourceSets.getByName("main").res.srcDir(rootProject.file("branding/res"))
    // The same text check as the phone, on both the JVM and a watch.
    sourceSets {
        getByName("test").kotlin.directories.addAll(listOf("src/sharedTest/java", "../core/hud/src/sharedTest/java"))
        getByName("androidTest").kotlin.directories.addAll(listOf("src/sharedTest/java", "../core/hud/src/sharedTest/java"))
    }
    namespace = "net.techbuz.ridehud"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "net.techbuz.ridehud"
        minSdk = 30
        targetSdk = 36
        versionCode = (rootProject.extra["rideHudVersionCodeBase"] as Int) * 10 + 1
        versionName = rootProject.extra["rideHudVersionName"] as String
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    @Suppress("UNCHECKED_CAST")
    val uploadKey = rootProject.extra["rideHudUploadKey"] as Map<String, String>
    val uploadSigning = if (uploadKey.isEmpty()) null else signingConfigs.create("upload") {
        storeFile = rootProject.file(uploadKey.getValue("RIDEHUD_UPLOAD_STORE_FILE"))
        storePassword = uploadKey.getValue("RIDEHUD_UPLOAD_STORE_PASSWORD")
        keyAlias = uploadKey.getValue("RIDEHUD_UPLOAD_KEY_ALIAS")
        // keytool writes PKCS12 stores, where the key and the store share one password.
        keyPassword = storePassword
    }

    buildTypes {
        release {
            signingConfig = uploadSigning
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    useLibrary("wear-sdk")
    buildFeatures {
        compose = true
    }
    // The rider can switch languages while both devices are offline.
    bundle {
        language {
            enableSplit = false
        }
    }
    testOptions.unitTests.isIncludeAndroidResources = true
    androidResources {
        generateLocaleConfig = true
        localeFilters += listOf("en", "de", "fr", "es", "it", "nl", "ja", "ko", "ta", "hi")
    }
}

apply(from = rootProject.file("gradle/robolectric.gradle.kts"))

dependencies {
    constraints {
        implementation(libs.androidx.fragment) {
            because("androidx.wear:wear:1.4.0 pulls fragment 1.2.4; ActivityResult APIs require 1.3.0+")
        }
    }
    implementation(project(":core:protocol"))
    implementation(project(":core:hud"))
    implementation(libs.play.services.wearable)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.wear)
    implementation(libs.androidx.wear.ongoing)
    implementation(libs.androidx.wear.phone.interactions)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.compose.ui.tooling)
    implementation(libs.androidx.wear.tooling.preview)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.core.splashscreen)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}