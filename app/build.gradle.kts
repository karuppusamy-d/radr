import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}
val stadiaApiKey: String = localProps.getProperty("STADIA_MAPS_API_KEY", "").trim()
val backendProxyUrl: String = (
    providers.gradleProperty("RADR_BACKEND_PROXY_URL").orNull
        ?: localProps.getProperty("RADR_BACKEND_PROXY_URL", "")
    ).trim()
val firebaseWebApiKey: String = (
    providers.gradleProperty("RADR_FIREBASE_WEB_API_KEY").orNull
        ?: localProps.getProperty("RADR_FIREBASE_WEB_API_KEY")
        ?: localProps.getProperty("FIREBASE_WEB_API_KEY", "")
    ).trim()
val firebaseGoogleWebClientId: String = (
    providers.gradleProperty("RADR_FIREBASE_GOOGLE_WEB_CLIENT_ID").orNull
        ?: localProps.getProperty("RADR_FIREBASE_GOOGLE_WEB_CLIENT_ID")
        ?: localProps.getProperty("FIREBASE_GOOGLE_WEB_CLIENT_ID")
        ?: localProps.getProperty("GOOGLE_WEB_CLIENT_ID", "")
    ).trim()
val firebaseAuthDomain: String = (
    providers.gradleProperty("RADR_FIREBASE_AUTH_DOMAIN").orNull
        ?: localProps.getProperty("RADR_FIREBASE_AUTH_DOMAIN")
        ?: localProps.getProperty("FIREBASE_AUTH_DOMAIN")
        ?: "radr-app.firebaseapp.com"
    ).trim().ifEmpty { "radr-app.firebaseapp.com" }

fun playProductIds(property: String): String {
    val raw = providers.gradleProperty(property).orNull ?: localProps.getProperty(property, "")
    val ids = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    require(ids.all { it.matches(Regex("[a-z0-9_][a-z0-9_.]*")) }) { "Invalid Play product ID in $property" }
    return "\"" + ids.joinToString(",") + "\""
}

android {
    sourceSets.getByName("main").res.srcDir(rootProject.file("branding/res"))
    namespace = "com.radr.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.radr.app"
        minSdk = 25
        targetSdk = 36
        versionCode = (rootProject.extra["radrVersionCodeBase"] as Int) * 10
        versionName = rootProject.extra["radrVersionName"] as String

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "BACKEND_PROXY_URL", "\"${backendProxyUrl.replace("\"", "\\\"")}\"")
        buildConfigField("String", "FIREBASE_WEB_API_KEY", "\"${firebaseWebApiKey.replace("\"", "\\\"")}\"")
        buildConfigField("String", "FIREBASE_GOOGLE_WEB_CLIENT_ID", "\"${firebaseGoogleWebClientId.replace("\"", "\\\"")}\"")
        buildConfigField("String", "FIREBASE_AUTH_DOMAIN", "\"${firebaseAuthDomain.replace("\"", "\\\"")}\"")
        manifestPlaceholders["firebaseAuthHost"] = firebaseAuthDomain
        ndk {
            // Strip unused JNA legacy ABIs (armeabi, mips, mips64) that do not apply to minSdk 25+.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("foss") {
            dimension = "distribution"
            buildConfigField("String", "DISTRIBUTION_CHANNEL", "\"foss\"")
            buildConfigField("boolean", "PLAY_BILLING_ENABLED", "false")
        }
        create("play") {
            buildConfigField("String", "PLAY_PRO_SUBSCRIPTION_IDS", playProductIds("PLAY_PRO_SUBSCRIPTION_IDS"))
            buildConfigField("String", "PLAY_PRO_LIFETIME_IDS", playProductIds("PLAY_PRO_LIFETIME_IDS"))
            dimension = "distribution"
            for (key in listOf("FIREBASE_PROJECT_ID", "FIREBASE_APP_ID")) {
                val value = providers.gradleProperty("RADR_$key").orNull
                    ?: localProps.getProperty("RADR_$key")
                    ?: localProps.getProperty(key, "")
                buildConfigField("String", key, "\"${value.trim().replace("\"", "\\\"")}\"")
            }
            buildConfigField("String", "DISTRIBUTION_CHANNEL", "\"play\"")
            buildConfigField("boolean", "PLAY_BILLING_ENABLED", "true")
        }
    }

    buildTypes {
        debug {
            // Keep local dev Stadia keys confined to debug builds; release builds route through the backend proxy.
            buildConfigField("String", "STADIA_MAPS_API_KEY", "\"${stadiaApiKey.replace("\"", "\\\"")}\"")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            buildConfigField("String", "STADIA_MAPS_API_KEY", "\"\"")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // The rider can switch languages while both devices are offline.
    bundle {
        language {
            enableSplit = false
        }
    }
    androidResources {
        generateLocaleConfig = true
        localeFilters += listOf("en", "de", "fr", "es", "it", "nl", "ja", "ko", "ta", "hi")
    }
    testOptions.unitTests.isIncludeAndroidResources = true
}

// Gradle fetches and caches the Android build Robolectric runs on, so the tests themselves never use the network.
val robolectricAndroid: Configuration by configurations.creating { isTransitive = false }
val robolectricAndroidDir = tasks.register<Sync>("robolectricAndroid") {
    from(robolectricAndroid)
    into(layout.buildDirectory.dir("robolectric"))
}
tasks.withType<Test>().configureEach {
    dependsOn(robolectricAndroidDir)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", layout.buildDirectory.dir("robolectric").get().asFile.path)
}

dependencies {
    robolectricAndroid(libs.robolectric.android.all)
    add("playImplementation", libs.play.billing)
    add("playImplementation", libs.androidx.lifecycle.process)
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(project(":core:protocol"))
    implementation(project(":core:hud"))
    implementation(project(":offline-valhalla"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.play.services.wearable)
    implementation(libs.play.services.location)
    implementation(libs.maplibre.android.sdk)
    implementation(libs.ferrostar.core)
    implementation(libs.okhttp)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
    "playImplementation"(libs.firebase.appcheck.playintegrity)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.zstd.jni)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}