plugins {
    application
    kotlin("jvm") version "2.2.21"
    kotlin("plugin.serialization") version "2.2.21"
    id("com.gradleup.shadow") version "9.1.0"
}

group = "jp.yappo.pologen"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {
    // Kotest
    val kotestVersion = "5.9.1"
    testImplementation("io.kotest:kotest-runner-junit5-jvm:$kotestVersion")
    testImplementation("io.kotest:kotest-assertions-core-jvm:$kotestVersion")

    // Kotlin
    testImplementation(kotlin("test"))
    implementation(kotlin("stdlib"))

    implementation("com.google.code.gson:gson:2.11.0")

    // App deps
    implementation("org.jetbrains:markdown:0.7.3")
    implementation("org.apache.commons:commons-text:1.15.0")
    implementation("com.akuleshov7:ktoml-core:0.7.1")
    implementation("com.akuleshov7:ktoml-file:0.7.1")
    implementation("gg.jte:jte:3.2.3")
    implementation("gg.jte:jte-kotlin:3.2.3")
    implementation("org.imgscalr:imgscalr-lib:4.2")
    implementation("org.jsoup:jsoup:1.22.1")
}

tasks.test {
    useJUnitPlatform()
    // Run Kotest Specs (Gradle default includes *Test / *Tests only)
    include("**/*Test.class", "**/*Tests.class", "**/*Spec.class")
}

application {
    mainClass = "jp.yappo.pologen.MainKt"
}

tasks.jar {
    manifest {
        attributes["Main-Class"] = application.mainClass.get()
    }
}

tasks.shadowJar {
    manifest {
        attributes["Main-Class"] = application.mainClass.get()
    }
}

kotlin {
    jvmToolchain(21)
}

val editorSources = layout.projectDirectory.dir("editor")
val npmCommand = if (System.getProperty("os.name").startsWith("Windows")) listOf("cmd", "/c", "npm") else listOf("npm")

val installEditorDependencies by tasks.registering(Exec::class) {
    workingDir(editorSources)
    inputs.files(editorSources.asFileTree.matching { include("package*.json") })
    outputs.dir(editorSources.dir("node_modules"))
    commandLine(npmCommand + listOf("ci", "--no-audit", "--no-fund"))
}

val bundleEditor by tasks.registering(Exec::class) {
    dependsOn(installEditorDependencies)
    workingDir(editorSources)
    inputs.files(editorSources.asFileTree.matching { include("*.ts", "package*.json") })
    outputs.file(layout.buildDirectory.file("generated/editor-resources/editor/editor.js"))
    commandLine(npmCommand + listOf("run", "build"))
}

sourceSets.main { resources.srcDir(layout.buildDirectory.dir("generated/editor-resources")) }
tasks.processResources { dependsOn(bundleEditor) }
