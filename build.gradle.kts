// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.cyclonedx)
}

val rideHudVersionName: String = java.util.Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}.getProperty("version").orEmpty().trim()
val rideHudVersionParts = Regex("""(\d+)\.(\d+)\.(\d+)(?:-rc\.(\d+))?""").matchEntire(rideHudVersionName)?.destructured
    ?: error("version.properties: '$rideHudVersionName' is not X.Y.Z or X.Y.Z-rc.N")

// A candidate (stage N) orders below its final (stage 99), and modules append a form-factor digit so phone and watch codes never collide on Play.
val rideHudVersionCodeBase: Int = rideHudVersionParts.let { (major, minor, patch, rc) ->
    val stage = if (rc.isEmpty()) 99 else rc.toInt()
    require(major.toInt() <= 209 && minor.toInt() <= 99 && patch.toInt() <= 99 && (rc.isEmpty() || stage <= 98)) {
        "version.properties: '$rideHudVersionName' does not fit the versionCode scheme"
    }
    ((major.toInt() * 100 + minor.toInt()) * 100 + patch.toInt()) * 100 + stage
}
extra["rideHudVersionName"] = rideHudVersionName
extra["rideHudVersionCodeBase"] = rideHudVersionCodeBase
version = rideHudVersionName

// The release SBOM lists what ships in release builds only, never test, lint or build tooling.
allprojects {
    tasks.withType<org.cyclonedx.gradle.CyclonedxDirectTask>().configureEach {
        includeConfigs.set(listOf("releaseRuntimeClasspath", "fossReleaseRuntimeClasspath", "playReleaseRuntimeClasspath", "runtimeClasspath"))
    }
}
