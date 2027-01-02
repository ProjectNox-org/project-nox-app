plugins {
    kotlin("jvm") version "2.4.0"
}

group = "org.projectnox.desktop"
version = "0.1.0"

repositories {
    mavenCentral()
    maven("https://jitpack.io")
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation("de.femtopedia.dex2jar:dex-translator:2.4.39")
    implementation("com.squareup.okhttp3:okhttp-jvm:5.4.0")
    implementation("com.squareup.okhttp3:okhttp-brotli:5.4.0")
    implementation("com.squareup.okhttp3:okhttp-zstd:5.4.0")
    implementation("com.github.luben:zstd-jni:1.6.0-3")
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("org.jspecify:jspecify:1.0.0")
    implementation("io.reactivex:rxjava:1.3.8")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json-jvm:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json-okio-jvm:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-protobuf-jvm:1.11.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.18.2")
    implementation("org.json:json:20240303")
    implementation("org.mozilla:rhino:1.8.0")
    implementation("com.twelvemonkeys.imageio:imageio-webp:3.12.0")
    implementation("org.conscrypt:conscrypt-openjdk-uber:2.5.2")
    testImplementation(kotlin("test"))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    System.getenv("TMPDIR")?.takeIf { it.isNotBlank() }?.let { tmp ->
        systemProperty("java.io.tmpdir", tmp)
    }
}

tasks.test {
    useJUnitPlatform()
}

tasks.register<Jar>("fatJar") {
    archiveBaseName.set("nox-ext-bridge")
    archiveClassifier.set("")
    archiveVersion.set("")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest {
        attributes["Main-Class"] = "org.projectnox.desktop.bridge.MainKt"
        attributes["Multi-Release"] = "true"
    }
    from(sourceSets.main.get().output)
    dependsOn(configurations.runtimeClasspath)
    from({
        configurations.runtimeClasspath.get()
            .filter { it.name.endsWith(".jar") }
            .map { zipTree(it) }
    }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/*/module-info.class", "module-info.class")
    }
}

sourceSets {
    create("r27Test") {
        compileClasspath += sourceSets["main"].output + configurations["testCompileClasspath"]
        runtimeClasspath += output + compileClasspath + configurations["testRuntimeClasspath"]
    }
}

kotlin.target.compilations.getByName("r27Test").associateWith(
    kotlin.target.compilations.getByName("main")
)

tasks.register<Test>("r27Test") {
    description = "Runs R27 PT-BR extension compatibility & bridge regression tests"
    group = "verification"
    testClassesDirs = sourceSets["r27Test"].output.classesDirs
    classpath = sourceSets["r27Test"].runtimeClasspath
    useJUnitPlatform()
}

tasks.named("check") {
    dependsOn("r27Test")
}
