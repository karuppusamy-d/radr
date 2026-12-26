// Resolve each SDK separately so Gradle does not select only the newest version of the same artifact.
val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
val sdkJars = listOf("robolectric-android-legacy", "robolectric-android-all").map { alias ->
    configurations.detachedConfiguration(dependencies.create(catalog.findLibrary(alias).get().get())).apply {
        isTransitive = false
    }
}
val robolectricAndroidDir = tasks.register<Sync>("robolectricAndroid") {
    from(sdkJars)
    into(layout.buildDirectory.dir("robolectric"))
}
tasks.withType<Test>().configureEach {
    dependsOn(robolectricAndroidDir)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", layout.buildDirectory.dir("robolectric").get().asFile.path)
}
