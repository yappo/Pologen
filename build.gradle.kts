plugins {
    application
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.serialization") version "2.4.21"
    id("com.gradleup.shadow") version "9.6.1"
}

group = "jp.yappo.pologen"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {
    // Kotest
    val kotestVersion = "6.2.7"
    testImplementation("io.kotest:kotest-runner-junit5-jvm:$kotestVersion")
    testImplementation("io.kotest:kotest-assertions-core-jvm:$kotestVersion")

    // Kotlin
    testImplementation(kotlin("test"))
    implementation(platform(kotlin("bom")))
    implementation(kotlin("stdlib"))

    implementation("com.google.code.gson:gson:2.15.0")

    // App deps
    implementation("org.jetbrains:markdown:0.7.18")
    implementation("org.apache.commons:commons-text:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.13.0")
    implementation("com.akuleshov7:ktoml-core:0.7.1")
    implementation("com.akuleshov7:ktoml-file:0.7.1")
    implementation("gg.jte:jte:3.2.5")
    implementation("gg.jte:jte-kotlin:3.2.5")
    // jte compiles templates at runtime and must read the metadata of our page models.
    runtimeOnly(kotlin("compiler-embeddable"))
    implementation("org.imgscalr:imgscalr-lib:4.2")
    implementation("org.jsoup:jsoup:1.24.1")
    compileOnly("org.jspecify:jspecify:1.0.1")

    // These transitive libraries are shipped inside the executable JAR.
    constraints {
        implementation("org.jetbrains:annotations:26.1.0")
        implementation("com.google.errorprone:error_prone_annotations:2.53.0")
        implementation("org.apache.commons:commons-lang3:3.22.0")
        implementation("com.squareup.okio:okio:3.18.2")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.11.0")
        // ktoml uses the datetime ABI retained by the compatibility distribution.
        implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.8.0-0.6.x-compat")
    }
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
    filesMatching("META-INF/*.kotlin_module") { duplicatesStrategy = DuplicatesStrategy.INCLUDE }
    manifest {
        attributes["Main-Class"] = application.mainClass.get()
    }
}

kotlin {
    jvmToolchain(21)
}

val editorSources = layout.projectDirectory.dir("editor")
val npmCommand = if (System.getProperty("os.name").startsWith("Windows")) listOf("cmd", "/c", "npm") else listOf("npm")

val installEditorDependencies = tasks.register<Exec>("installEditorDependencies") {
    workingDir(editorSources)
    inputs.files(editorSources.asFileTree.matching { include("package*.json") })
    outputs.dir(editorSources.dir("node_modules"))
    commandLine(npmCommand + listOf("ci", "--no-audit", "--no-fund"))
}

val bundleEditor = tasks.register<Exec>("bundleEditor") {
    dependsOn(installEditorDependencies)
    workingDir(editorSources)
    inputs.files(editorSources.asFileTree.matching { include("*.ts", "package*.json") })
    outputs.file(layout.buildDirectory.file("generated/editor-resources/editor/editor.js"))
    commandLine(npmCommand + listOf("run", "build"))
}

sourceSets.main { resources.srcDir(layout.buildDirectory.dir("generated/editor-resources")) }
tasks.processResources { dependsOn(bundleEditor) }
