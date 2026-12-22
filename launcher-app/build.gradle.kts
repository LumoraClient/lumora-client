import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

import java.security.MessageDigest

plugins {
    application
}

dependencies {
    implementation(project(":launcher-core"))
    implementation(libs.flatlaf)
    implementation(libs.flatlaf.inter)
    // WebP images (mod icons and screenshots from Modrinth) through ImageIO
    implementation(libs.twelvemonkeys.webp)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

application {
    mainClass.set("dev.lumora.launcher.app.Main")
}

val appName = "LumoraLauncher"
val bundledMod: Configuration = configurations.create("bundledMod") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    // Our own companion mod (one build per Minecraft version) is the only mod shipped inside the distribution
    // (GPL-3.0, own code).
    @Suppress("UNCHECKED_CAST")
    for (v in gradle.extra["lumoraClientVersions"] as List<String>) {
        bundledMod(project(path = ":client-mc$v", configuration = "runtimeElements")) { isTransitive = false }
    }
    // the Lumora Client for mod loaders: Fabric/Quilt (-fabric.jar) and Forge/NeoForge (-forge.jar)
    @Suppress("UNCHECKED_CAST")
    for (v in gradle.extra["lumoraFabricVersions"] as List<String>) {
        bundledMod(project(path = ":client-mc$v", configuration = "fabricElements")) { isTransitive = false }
    }
    @Suppress("UNCHECKED_CAST")
    for (v in gradle.extra["lumoraForgeVersions"] as List<String>) {
        bundledMod(project(path = ":client-mc$v", configuration = "forgeElements")) { isTransitive = false }
    }
    // LumoraVoice, built into the client but shipped once (bundled/lumora-voice.jar, -Dlumora.builtinAddons)
    bundledMod(project(path = ":lumora-voice", configuration = "runtimeElements")) { isTransitive = false }
    // the Lumora Loader (starts profiles with loader "lumora" without a mod loader)
    bundledMod(project(path = ":lumora-loader", configuration = "runtimeElements")) { isTransitive = false }
}

fun sha(file: File, algorithm: String): String =
    MessageDigest.getInstance(algorithm).digest(file.readBytes()).joinToString("") { "%02x".format(it) }

/** build/bundled: companion mod jar + bundled-mods.json (file name -> SHA-512). */
val stageBundled = tasks.register("stageBundled") {
    val out = layout.buildDirectory.dir("bundled")
    inputs.files(bundledMod)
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
        @Suppress("UNCHECKED_CAST")
        val expected = (gradle.extra["lumoraClientVersions"] as List<String>).map { "lumora-client-mc$it.jar" }
        @Suppress("UNCHECKED_CAST")
        val variants = (gradle.extra["lumoraFabricVersions"] as List<String>).map { "lumora-client-mc$it-fabric.jar" } +
            (gradle.extra["lumoraForgeVersions"] as List<String>).map { "lumora-client-mc$it-forge.jar" }
        val missing = (expected + variants).filter { name -> bundledMod.files.none { it.name == name } }
        check(missing.isEmpty()) { "companion mod jars missing: $missing" }
        dir.resolve("bundled-mods.json").writeText("{\n" + entries.joinToString(",\n") + "\n}\n")
    }
}

tasks.named<JavaExec>("run") {
    dependsOn(stageBundled)
    systemProperty("lumora.bundledDir", layout.buildDirectory.dir("bundled").get().asFile.absolutePath)
}

// ------------------------------------------------------------------------------------------------
// Windows packaging with jpackage (JDK tool). Produces a native LumoraLauncher.exe with a bundled,
// jlink-trimmed Java runtime, so end users need no Java installation for the launcher itself.
// ------------------------------------------------------------------------------------------------

val jdkHome = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) }
    .map { it.metadata.installationPath.asFile }

val jpackageInput = tasks.register<Sync>("jpackageInput") {
    from(tasks.jar)
    from(configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("jpackage/input"))
}

val jpackageImage = tasks.register<Exec>("jpackageImage") {
    group = "distribution"
    description = "Builds build/jpackage/image/LumoraLauncher (exe + runtime) with jpackage"
    dependsOn(jpackageInput, stageBundled)
    val image = layout.buildDirectory.dir("jpackage/image")
    val input = layout.buildDirectory.dir("jpackage/input")
    val bundled = layout.buildDirectory.dir("bundled")
    val icon = rootProject.file("packaging/icons/lumora.ico")
    val cliProps = rootProject.file("packaging/windows/cli-launcher.properties")
    inputs.dir(input)
    inputs.dir(bundled)
    inputs.files(icon, cliProps)
    outputs.dir(image)
    onlyIf { org.gradle.internal.os.OperatingSystem.current().isWindows }
    doFirst { project.delete(image) }
    val ver = project.version.toString().substringBefore('-')
    executable = jdkHome.get().resolve("bin/jpackage.exe").absolutePath
    args(
        "--type", "app-image",
        "--name", appName,
        "--app-version", ver,
        "--vendor", "Lumora Client contributors",
        "--description", "Lumora Client Launcher",
        "--input", input.get().asFile.absolutePath,
        "--main-jar", tasks.jar.get().archiveFileName.get(),
        "--main-class", application.mainClass.get(),
        "--icon", icon.absolutePath,
        "--app-content", bundled.get().asFile.absolutePath,
        "--java-options", "-Dlumora.bundledDir=\$APPDIR\\..\\bundled",
        "--java-options", "-Dfile.encoding=UTF-8",
        "--java-options", "-Xmx512m",
        "--java-options", "--enable-native-access=ALL-UNNAMED",
        "--add-modules", "java.base,java.desktop,java.logging,java.management,jdk.management,java.net.http,jdk.httpserver,jdk.unsupported,jdk.charsets,java.naming,jdk.naming.dns,jdk.accessibility",
        "--jlink-options", "--strip-debug --no-man-pages --no-header-files",
        "--add-launcher", "LumoraLauncherCli=${cliProps.absolutePath}",
        "--dest", image.get().asFile.absolutePath
    )
}

val releaseDir = rootProject.layout.buildDirectory.dir("release")

/** Output of :lumora-social-server:jar (fixed file name, see lumora-social-server/build.gradle.kts). */
val socialServerJar = rootProject.layout.projectDirectory.file("lumora-social-server/build/libs/lumora-social-server.jar")

val releaseDist = tasks.register("releaseDist") {
    group = "distribution"
    description = "Assembles build/release: app folder, Lumora Social server, zip, README.txt, licenses, SHA256SUMS.txt"
    dependsOn(jpackageImage, ":lumora-social-server:jar")
    inputs.file(socialServerJar)
    val image = layout.buildDirectory.dir("jpackage/image/$appName")
    inputs.dir(image)
    inputs.files(rootProject.file("LICENSE"), rootProject.file("docs/THIRD_PARTY_NOTICES.md"),
        rootProject.file("packaging/windows/README.txt"), rootProject.fileTree("packaging/licenses"))
    inputs.files(layout.buildDirectory.dir("portable")).optional()
    inputs.files(rootProject.fileTree("launcher-tauri/build") { include("*-setup.exe") }).optional()
    outputs.dir(releaseDir)
    doLast {
        val rel = releaseDir.get().asFile
        project.delete(rel)
        rel.mkdirs()
        val appDir = rel.resolve(appName)
        image.get().asFile.copyRecursively(appDir, overwrite = true)
        val licenses = appDir.resolve("licenses")
        licenses.mkdirs()
        rootProject.file("LICENSE").copyTo(licenses.resolve("LICENSE-GPL-3.0.txt"), true)
        rootProject.file("packaging/licenses").copyRecursively(licenses, true)
        rootProject.file("docs/THIRD_PARTY_NOTICES.md").copyTo(licenses.resolve("THIRD_PARTY_NOTICES.txt"), true)
        rootProject.file("packaging/windows/README.txt").copyTo(appDir.resolve("README.txt"), true)
        rootProject.file("packaging/windows/README.txt").copyTo(rel.resolve("README.txt"), true)
        rel.resolve("licenses").mkdirs()
        licenses.copyRecursively(rel.resolve("licenses"), true)

        // Lumora Social server for whoever hosts friends/chat (uses the launcher's Java runtime when next to it)
        val social = rel.resolve("LumoraSocialServer")
        social.mkdirs()
        socialServerJar.asFile.copyTo(social.resolve("lumora-social-server.jar"), true)
        rootProject.file("packaging/social/start-server.bat").copyTo(social.resolve("start-server.bat"), true)
        rootProject.file("docs/SOCIAL.md").copyTo(social.resolve("SOCIAL.md"), true)

        val zip = rel.resolve("LumoraClient-${project.version}-windows-x64.zip")
        ant.withGroovyBuilder {
            "zip"("destfile" to zip.absolutePath, "basedir" to rel.absolutePath, "includes" to "$appName/**,LumoraSocialServer/**")
        }
        val builtPortable = layout.buildDirectory.file("portable/LumoraClient.exe").get().asFile
        val portable = rel.resolve("LumoraClient.exe")
        if (builtPortable.exists()) {
            builtPortable.copyTo(portable, true)
        }
        // the Tauri launcher updates itself from this file: its name with the version is part of the signed list
        val setup = rel.resolve("LumoraLauncher-${project.version}-setup.exe")
        rootProject.file("launcher-tauri/build/${setup.name}").takeIf { it.exists() }?.copyTo(setup, true)
        val sums = listOfNotNull(portable.takeIf { it.exists() }, setup.takeIf { it.exists() }, appDir.resolve("$appName.exe"),
            appDir.resolve("LumoraLauncherCli.exe"), zip,
            social.resolve("lumora-social-server.jar"))
            .joinToString("") { f -> "${sha(f, "SHA-256")}  ${f.relativeTo(rel).invariantSeparatorsPath}\n" }
        rel.resolve("SHA256SUMS.txt").writeText(sums)
        // signature for the launcher self-update (packaging/SignRelease.java); the private key is never in the repository
        val keyFile = file((findProperty("lumoraSigningKey") as String?) ?: System.getenv("LUMORA_SIGNING_KEY")
            ?: (System.getProperty("user.home") + "/.lumora-signing/release-ed25519.key"))
        if (keyFile.exists()) {
            val der = Base64.getDecoder().decode(keyFile.readText().trim())
            val key = KeyFactory.getInstance("Ed25519").generatePrivate(PKCS8EncodedKeySpec(der))
            val s = Signature.getInstance("Ed25519")
            s.initSign(key)
            s.update(rel.resolve("SHA256SUMS.txt").readBytes())
            rel.resolve("SHA256SUMS.txt.sig").writeText(Base64.getEncoder().encodeToString(s.sign()) + "\n")
            println("SHA256SUMS.txt signed")
        } else {
            println("No signing key: SHA256SUMS.txt.sig not written (self-update needs it)")
        }
        println("Release written to $rel")
    }
}

/**
 * Portable single-file LumoraClient.exe: a small C# starter (compiled with the csc.exe of the .NET Framework 4.8
 * that ships with Windows) with the whole app image embedded as a resource. Double-click -> first start
 * extracts to %LOCALAPPDATA%\LumoraClient\portable\<hash> (SHA-256 verified) -> runs LumoraLauncher.exe.
 */
val portableExe = tasks.register("portableExe") {
    group = "distribution"
    description = "Builds the portable single-file LumoraClient.exe"
    dependsOn(jpackageImage)
    val image = layout.buildDirectory.dir("jpackage/image/$appName")
    val source = rootProject.file("packaging/windows/portable/PortableLauncher.cs")
    val icon = rootProject.file("packaging/icons/lumora.ico")
    inputs.dir(image)
    inputs.files(source, icon)
    val outFile = layout.buildDirectory.file("portable/LumoraClient.exe")
    outputs.file(outFile)
    val winDir = System.getenv("SystemRoot") ?: "C:\\Windows"
    val csc = File(winDir, "Microsoft.NET\\Framework64\\v4.0.30319\\csc.exe")
    onlyIf { org.gradle.internal.os.OperatingSystem.current().isWindows && csc.exists() }
    doLast {
        // csc from .NET Framework is not long-path aware: stage in %TEMP%
        val stage = File(System.getenv("TEMP"), "lumora-portable-${project.version}")
        project.delete(stage)
        stage.mkdirs()
        val zip = stage.resolve("app.zip")
        ant.withGroovyBuilder {
            "zip"("destfile" to zip.absolutePath, "basedir" to image.get().asFile.parentFile.absolutePath,
                "includes" to "$appName/**")
        }
        stage.resolve("version.txt").writeText(sha(zip, "SHA-256"))
        source.copyTo(stage.resolve("PortableLauncher.cs"), true)
        icon.copyTo(stage.resolve("lumora.ico"), true)
        val fw = csc.parentFile
        val proc = ProcessBuilder(csc.absolutePath, "/nologo", "/target:winexe", "/optimize+", "/platform:anycpu",
            "/out:LumoraClient.exe", "/win32icon:lumora.ico",
            "/resource:app.zip,app.zip", "/resource:version.txt,version.txt",
            "/reference:${fw.resolve("System.IO.Compression.dll")}",
            "/reference:${fw.resolve("System.IO.Compression.FileSystem.dll")}",
            "/reference:System.Windows.Forms.dll", "/reference:System.Drawing.dll",
            "PortableLauncher.cs").directory(stage).redirectErrorStream(true).start()
        val log = proc.inputStream.bufferedReader().readText()
        check(proc.waitFor() == 0) { "csc failed:\n$log" }
        val out = outFile.get().asFile
        out.parentFile.mkdirs()
        stage.resolve("LumoraClient.exe").copyTo(out, true)
        project.delete(stage)
        println("Portable EXE: $out (${out.length() / 1048576} MB)")
        // launchers up to 0.3.106 refuse self-updates above 200 MiB (LauncherUpdate.MAX_EXE was 200 MiB): a bigger EXE
        // would strand them on their version
        check(out.length() <= 200L * 1024 * 1024) {
            "Portable EXE is ${out.length() / 1048576} MiB: older launchers only update up to 200 MiB, make it smaller"
        }
    }
}

/**
 * Setup of the Tauri launcher (launcher-tauri): launcher-tauri/build/LumoraLauncher-<version>-setup.exe with the same
 * bundled Lumora jars. Needs Node.js, Rust and `npm ci` in launcher-tauri; a separate task, so the other builds do not.
 */
val tauriDir = rootProject.layout.projectDirectory.dir("launcher-tauri")
val tauriSetup = tasks.register<Exec>("tauriSetup") {
    group = "distribution"
    description = "Builds the setup of the Tauri launcher"
    dependsOn(stageBundled)
    onlyIf { org.gradle.internal.os.OperatingSystem.current().isWindows }
    workingDir(tauriDir)
    commandLine("node", "scripts/setup.mjs")
}

releaseDist.configure { mustRunAfter(portableExe, tauriSetup) }

tasks.jar {
    from(rootProject.file("LICENSE")) { rename { "LICENSE_lumora" } }
}
