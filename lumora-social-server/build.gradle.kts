// Lumora Social server: friends, groups and chat for Lumora clients. A single runnable jar
// (build/libs/lumora-social-server.jar, Gson, the PostgreSQL JDBC driver and lumora-social included). See docs/SOCIAL.md.
plugins {
    java
}

dependencies {
    implementation(project(":lumora-social"))
    // versions and version ranges of addons mean the same as in the client
    implementation(project(":lumora-api"))
    implementation(libs.gson)
    implementation("org.postgresql:postgresql:42.7.15")
    // real PostgreSQL in the tests (binaries from Maven Central, started in a temporary folder)
    testImplementation("io.zonky.test:embedded-postgres:2.1.0")
    testImplementation(enforcedPlatform("io.zonky.test.postgres:embedded-postgres-binaries-bom:"
            + providers.systemProperty("lumora.postgres").getOrElse("17.5.0")))
    // a second opinion on the formats of the end-to-end encryption; the server itself needs neither
    testImplementation("org.bouncycastle:bcprov-jdk18on:1.87")
    testImplementation("org.bouncycastle:bcmls-jdk18on:1.87")

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
}

// -Dlumora.load=1000: LoadTest with that many connections; -Dlumora.seed=...: the same random choices as in an earlier run;
// -Dlumora.exchange=...: E2eeExchangeTest with the folder of the Rust library;
// -Dlumora.talk=...: E2eeTalkTest with the program `talk` of the Rust library;
// -Dlumora.java=21: on the Java that packaging/server/install.sh sets up, instead of the one of the build;
// -Dlumora.postgres=12.22.0: on another PostgreSQL, such as the one of the official server
tasks.test {
    providers.systemProperty("lumora.java").orNull?.let { version ->
        javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(version)) })
    }
    for (name in listOf("lumora.load", "lumora.seed", "lumora.exchange", "lumora.talk")) {
        providers.systemProperty(name).orNull?.let { systemProperty(name, it) }
    }
    // the values shared with the Rust library (E2eeCases)
    inputs.file(rootProject.file("docs/social-e2ee/cases.json")).withPathSensitivity(PathSensitivity.RELATIVE)
    // the measurements are what a run with a chosen size is for
    testLogging.showStandardStreams = providers.systemProperty("lumora.load").isPresent
}

tasks.jar {
    archiveFileName.set("lumora-social-server.jar")
    manifest {
        attributes("Main-Class" to "dev.lumora.social.server.Main", "Implementation-Version" to project.version)
    }
    dependsOn(configurations.runtimeClasspath)
    from(configurations.runtimeClasspath.map { cp -> cp.filter { it.name.endsWith(".jar") }.map { zipTree(it) } }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/MANIFEST.MF", "module-info.class",
                "META-INF/versions/*/module-info.class")
    }
    // license of the bundled PostgreSQL JDBC driver (BSD-2-Clause), next to the ones of its own dependencies
    from(rootProject.file("packaging/licenses/BSD-2-Clause-pgjdbc.txt")) {
        into("META-INF")
    }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}
