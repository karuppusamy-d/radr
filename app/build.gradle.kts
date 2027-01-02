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
// Without this, a value under its old name would be skipped in silence and the build would have no sign-in.
val oldFirebaseNames = listOf("FIREBASE_WEB_API_KEY", "FIREBASE_GOOGLE_WEB_CLIENT_ID", "GOOGLE_WEB_CLIENT_ID", "FIREBASE_AUTH_DOMAIN", "FIREBASE_PROJECT_ID", "FIREBASE_APP_ID")
    .filter(localProps::containsKey)
check(oldFirebaseNames.isEmpty()) {
    "local.properties: the Firebase names now start with RIDEHUD_FIREBASE_. Rename ${oldFirebaseNames.joinToString()} (docs/firebase-setup.md)."
}
val stadiaApiKey: String = localProps.getProperty("STADIA_MAPS_API_KEY", "").trim()
val backendProxyUrl: String = (
    providers.gradleProperty("RIDEHUD_BACKEND_PROXY_URL").orNull
        ?: localProps.getProperty("RIDEHUD_BACKEND_PROXY_URL", "")
    ).trim()
val firebaseWebApiKey: String = (
    providers.gradleProperty("RIDEHUD_FIREBASE_WEB_API_KEY").orNull
        ?: localProps.getProperty("RIDEHUD_FIREBASE_WEB_API_KEY", "")
    ).trim()
val firebaseGoogleWebClientId: String = (
    providers.gradleProperty("RIDEHUD_FIREBASE_GOOGLE_WEB_CLIENT_ID").orNull
        ?: localProps.getProperty("RIDEHUD_FIREBASE_GOOGLE_WEB_CLIENT_ID", "")
    ).trim()
val firebaseAuthDomain: String = (
    providers.gradleProperty("RIDEHUD_FIREBASE_AUTH_DOMAIN").orNull
        ?: localProps.getProperty("RIDEHUD_FIREBASE_AUTH_DOMAIN")
        ?: "ridehud-app.firebaseapp.com"
    ).trim().ifEmpty { "ridehud-app.firebaseapp.com" }

// The screens hide group rides while this is off. It does not switch the server, see docs/group-rides-server.md.
val groupRidesEnabled: Boolean = (
    providers.gradleProperty("RIDEHUD_GROUP_RIDES_ENABLED").orNull
        ?: localProps.getProperty("RIDEHUD_GROUP_RIDES_ENABLED", "")
    ).trim() == "true"

// Whether this phone asks for live positions and agrees to them. Of its own, because group rides can go out before them, and nothing without group rides.
val groupPositionsEnabled: Boolean = groupRidesEnabled && (
    providers.gradleProperty("RIDEHUD_GROUP_POSITIONS_ENABLED").orNull
        ?: localProps.getProperty("RIDEHUD_GROUP_POSITIONS_ENABLED", "")
    ).trim() == "true"

// One place for the host of an invite: the links the app makes and the ones it opens can then never differ.
val rideInviteHost: String = providers.fileContents(layout.projectDirectory.file("src/main/java/net/techbuz/ridehud/data/group/RideInvite.kt")).asText.get()
    .let { Regex("""const val HOST = "([a-z0-9.-]+)"""").find(it)?.groupValues?.get(1) ?: error("RideInvite.HOST was not found") }

fun playProductIds(property: String): String {
    val raw = providers.gradleProperty(property).orNull ?: localProps.getProperty(property, "")
    val ids = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    require(ids.all { it.matches(Regex("[a-z0-9_][a-z0-9_.]*")) }) { "Invalid Play product ID in $property" }
    return "\"" + ids.joinToString(",") + "\""
}

android {
    sourceSets.getByName("main").res.srcDir(rootProject.file("branding/res"))
    namespace = "net.techbuz.ridehud"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "net.techbuz.ridehud"
        minSdk = 25
        targetSdk = 36
        versionCode = (rootProject.extra["rideHudVersionCodeBase"] as Int) * 10
        versionName = rootProject.extra["rideHudVersionName"] as String

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "BACKEND_PROXY_URL", "\"${backendProxyUrl.replace("\"", "\\\"")}\"")
        buildConfigField("String", "FIREBASE_WEB_API_KEY", "\"${firebaseWebApiKey.replace("\"", "\\\"")}\"")
        buildConfigField("String", "FIREBASE_GOOGLE_WEB_CLIENT_ID", "\"${firebaseGoogleWebClientId.replace("\"", "\\\"")}\"")
        buildConfigField("String", "FIREBASE_AUTH_DOMAIN", "\"${firebaseAuthDomain.replace("\"", "\\\"")}\"")
        buildConfigField("boolean", "GROUP_RIDES_ENABLED", "$groupRidesEnabled")
        buildConfigField("boolean", "GROUP_POSITIONS_ENABLED", "$groupPositionsEnabled")
        manifestPlaceholders["firebaseAuthHost"] = firebaseAuthDomain
        manifestPlaceholders["rideInviteHost"] = rideInviteHost
        ndk {
            // Strip unused JNA legacy ABIs (armeabi, mips, mips64) that do not apply to minSdk 25+.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
        }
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

    flavorDimensions += "distribution"
    productFlavors {
        create("foss") {
            dimension = "distribution"
            buildConfigField("String", "DISTRIBUTION_CHANNEL", "\"foss\"")
            buildConfigField("boolean", "PLAY_BILLING_ENABLED", "false")
        }
        create("play") {
            signingConfig = uploadSigning
            buildConfigField("String", "PLAY_PRO_SUBSCRIPTION_IDS", playProductIds("PLAY_PRO_SUBSCRIPTION_IDS"))
            buildConfigField("String", "PLAY_PRO_LIFETIME_IDS", playProductIds("PLAY_PRO_LIFETIME_IDS"))
            dimension = "distribution"
            for (key in listOf("FIREBASE_PROJECT_ID", "FIREBASE_APP_ID")) {
                val value = providers.gradleProperty("RIDEHUD_$key").orNull
                    ?: localProps.getProperty("RIDEHUD_$key", "")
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
    // One list of screens for the text audit on the JVM and on a device.
    sourceSets {
        // Only then does Android learn of the invite links at all. A page that is not hosted yet would also spoil the check of the sign-in link on Android 11 and older.
        if (groupRidesEnabled) getByName("play").manifest.srcFile("src/groupRides/AndroidManifest.xml")
        getByName("test").kotlin.directories.addAll(listOf("src/sharedTest/java", "../core/hud/src/sharedTest/java"))
        getByName("androidTest").kotlin.directories.addAll(listOf("src/sharedTest/java", "../core/hud/src/sharedTest/java"))
    }
}

apply(from = rootProject.file("gradle/robolectric.gradle.kts"))

dependencies {
    add("playImplementation", libs.play.billing)
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(project(":core:protocol"))
    implementation(project(":core:hud"))
    implementation(project(":offline-valhalla"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.lifecycle.process)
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
    implementation(libs.tink.android)
    implementation(libs.zxing.core)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
    "playImplementation"(libs.firebase.appcheck.playintegrity)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.zstd.jni)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}