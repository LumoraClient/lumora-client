// Minecraft-independent implementation of the Lumora API: event bus, addon manager, widget registry,
// HUD layout persistence, editor logic, keybinds, tasks and notifications. The version adapters in
// client/mc<version> connect it to Minecraft through the Platform interface.
plugins {
    `java-library`
}

dependencies {
    api(project(":lumora-api"))
    api(project(":lumora-social"))
    // Minecraft ships Gson on every supported version; the companion mod does not bundle it. Compiled against the
    // oldest one (Gson 2.2.4 in Minecraft 1.8.9 / 1.12.2); the tests run with the current Gson.
    compileOnly(libs.gson.minecraft.min)
    // the same for JNA, which every supported version ships, too
    compileOnly(libs.jna.minecraft.min)

    testImplementation(libs.gson)
    testImplementation(libs.jna)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
}

tasks.processResources {
    // the addon store checks the signatures of the addons with the launcher's release key (one source, no copy in git)
    from(rootProject.file("launcher-tauri/resources/update-key.pub")) { into("lumora") }
}

tasks.test {
    // tests that start the whole client keep its cosmetics in memory; the usual 512 MB are not enough for all of them
    maxHeapSize = "1g"
    // no test may ever ask the real addon store: a closed port on this computer instead
    systemProperty("lumora.addons.store", "http://127.0.0.1:9/api/v1")
    // nor the skins of players
    systemProperty("lumora.skinFaces", "off")
}
