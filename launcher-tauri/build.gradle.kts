// The Lumora Launcher (Rust, Tauri 2, Svelte) and the release folder. The launcher itself is built by cargo and npm;
// Gradle builds the Lumora jars it ships and calls scripts/setup.mjs.
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

plugins {
    base
}

val bundledMod: Configuration = configurations.create("bundledMod") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

@Suppress("UNCHECKED_CAST")
fun versions(key: String) = gradle.extra[key] as List<String>

dependencies {
    // Our own client (one build per Minecraft version) is the only mod shipped with the launcher (GPL-3.0, own code).
    for (v in versions("lumoraClientVersions")) {
        bundledMod(project(path = ":client-mc$v", configuration = "runtimeElements")) { isTransitive = false }
    }
    // the Lumora Client for mod loaders: Fabric/Quilt (-fabric.jar) and Forge/NeoForge (-forge.jar)
    for (v in versions("lumoraFabricVersions")) {
        bundledMod(project(path = ":client-mc$v", configuration = "fabricElements")) { isTransitive = false }
    }
    for (v in versions("lumoraForgeVersions")) {
        bundledMod(project(path = ":client-mc$v", configuration = "forgeElements")) { isTransitive = false }
    }
    // the Lumora Loader (starts profiles with loader "lumora" without a mod loader)
    bundledMod(project(path = ":lumora-loader", configuration = "runtimeElements")) { isTransitive = false }
}

fun sha(file: File, algorithm: String): String {
    val digest = MessageDigest.getInstance(algorithm)
    file.inputStream().use { input ->
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** build/native: the encryption library for every system, built on GitHub (docs/BUILD.md). */
val nativeDir = layout.buildDirectory.dir("native")
val nativeNames = listOf("lumora-e2ee-windows-x64.dll", "lumora-e2ee-macos.dylib", "lumora-e2ee-linux-x64.so")

/** build/bundled: the Lumora jars, the encryption library + bundled-mods.json (file name -> SHA-512). */
val stageBundled = tasks.register("stageBundled") {
    group = "build"
    description = "Collects the Lumora jars of every Minecraft version in launcher-tauri/build/bundled"
    val out = layout.buildDirectory.dir("bundled")
    inputs.files(bundledMod)
    inputs.files(fileTree(nativeDir))
    outputs.dir(out)
    doLast {
        val dir = out.get().asFile
        project.delete(dir)
        dir.mkdirs()
        val entries = mutableListOf<String>()
        bundledMod.files.filter { it.name.endsWith(".jar") }.forEach { jar ->
            val target = dir.resolve(jar.name)
            jar.copyTo(target, overwrite = true)
            entries += "  \"${jar.name}\": \"${sha(target, "SHA-512")}\""
        }
        val sums = nativeDir.get().file("SHA256SUMS.txt").asFile
        if (sums.isFile) {
            val hashes = sums.readLines().filter { it.isNotBlank() }.associate { line ->
                val (hash, name) = line.trim().split(Regex("\\s+\\*?"))
                name to hash
            }
            for (name in nativeNames) {
                val target = nativeDir.get().file(name).asFile.copyTo(dir.resolve(name), overwrite = true)
                check(sha(target, "SHA-256") == hashes[name]) { "$name does not match SHA256SUMS.txt" }
                entries += "  \"$name\": \"${sha(target, "SHA-512")}\""
            }
        } else {
            logger.warn("No encryption library in ${nativeDir.get()}: enough for development, not for a setup or a build (docs/BUILD.md)")
        }
        val expected = versions("lumoraClientVersions").map { "lumora-client-mc$it.jar" } +
            versions("lumoraFabricVersions").map { "lumora-client-mc$it-fabric.jar" } +
            versions("lumoraForgeVersions").map { "lumora-client-mc$it-forge.jar" }
        val missing = expected.filter { name -> bundledMod.files.none { it.name == name } }
        check(missing.isEmpty()) { "Lumora jars missing: $missing" }
        dir.resolve("bundled-mods.json").writeText("{\n" + entries.joinToString(",\n") + "\n}\n")
    }
}

/** build/LumoraLauncher-<version>-setup.exe, on macOS LumoraLauncher-<version>.dmg, on Linux .AppImage and .deb. Needs Node.js, Rust and `npm ci` in this folder. */
val setup = tasks.register<Exec>("setup") {
    group = "distribution"
    description = "Builds the setup of the launcher"
    dependsOn(stageBundled)
    onlyIf { org.gradle.internal.os.OperatingSystem.current().let { it.isWindows || it.isMacOsX || it.isLinux } }
    workingDir(layout.projectDirectory)
    commandLine("node", "scripts/setup.mjs")
}

/** Output of :lumora-social-server:jar (fixed file name, see lumora-social-server/build.gradle.kts). */
val socialServerJar = rootProject.layout.projectDirectory.file("lumora-social-server/build/libs/lumora-social-server.jar")

tasks.register("releaseDist") {
    group = "distribution"
    description = "Assembles build/release: setup, Lumora Social server, README.txt, licenses, signed SHA256SUMS.txt"
    dependsOn(setup, ":lumora-social-server:jar")
    val releaseDir = rootProject.layout.buildDirectory.dir("release")
    val setupName = "LumoraLauncher-${project.version}-setup.exe"
    val built = layout.buildDirectory.file(setupName)
    inputs.files(built, socialServerJar, rootProject.file("LICENSE"), rootProject.file("docs/THIRD_PARTY_NOTICES.md"),
        rootProject.file("docs/SOCIAL.md"), rootProject.fileTree("packaging/licenses"), rootProject.fileTree("packaging/social"),
        rootProject.file("packaging/windows/README.txt"))
    outputs.dir(releaseDir)
    doLast {
        val rel = releaseDir.get().asFile
        project.delete(rel)
        rel.mkdirs()
        // the launcher updates itself from this file: its name with the version is part of the signed list
        val setupFile = built.get().asFile.copyTo(rel.resolve(setupName))
        // The Java launcher (up to 0.3.107) only updates itself to a file of this name and starts it: it gets the
        // setup of this launcher, which takes over its data at the first start.
        val bridge = setupFile.copyTo(rel.resolve("LumoraClient.exe"))
        rootProject.file("packaging/windows/README.txt").copyTo(rel.resolve("README.txt"))
        val licenses = rel.resolve("licenses")
        rootProject.file("packaging/licenses").copyRecursively(licenses)
        rootProject.file("LICENSE").copyTo(licenses.resolve("LICENSE-GPL-3.0.txt"))
        rootProject.file("docs/THIRD_PARTY_NOTICES.md").copyTo(licenses.resolve("THIRD_PARTY_NOTICES.txt"))

        // Lumora Social server for whoever hosts friends/chat (needs Java 21 or newer)
        val social = rel.resolve("LumoraSocialServer")
        socialServerJar.asFile.copyTo(social.resolve("lumora-social-server.jar"))
        rootProject.file("packaging/social/start-server.bat").copyTo(social.resolve("start-server.bat"))
        rootProject.file("docs/SOCIAL.md").copyTo(social.resolve("SOCIAL.md"))
        val zip = rel.resolve("LumoraSocialServer-${project.version}.zip")
        ant.withGroovyBuilder {
            "zip"("destfile" to zip.absolutePath, "basedir" to rel.absolutePath, "includes" to "LumoraSocialServer/**,licenses/**")
        }

        rel.resolve("SHA256SUMS.txt").writeText(listOf(setupFile, bridge, zip).joinToString("") { "${sha(it, "SHA-256")}  ${it.name}\n" })
        // signature for the self-update (packaging/SignRelease.java); the private key is never in the repository
        val keyFile = file((findProperty("lumoraSigningKey") as String?) ?: System.getenv("LUMORA_SIGNING_KEY")
            ?: (System.getProperty("user.home") + "/.lumora-signing/release-ed25519.key"))
        if (keyFile.exists()) {
            val der = Base64.getDecoder().decode(keyFile.readText().trim())
            val s = Signature.getInstance("Ed25519")
            s.initSign(KeyFactory.getInstance("Ed25519").generatePrivate(PKCS8EncodedKeySpec(der)))
            s.update(rel.resolve("SHA256SUMS.txt").readBytes())
            rel.resolve("SHA256SUMS.txt.sig").writeText(Base64.getEncoder().encodeToString(s.sign()) + "\n")
            println("SHA256SUMS.txt signed")
        } else {
            println("No signing key: SHA256SUMS.txt.sig not written (self-update needs it)")
        }
        println("Release written to $rel")
    }
}
