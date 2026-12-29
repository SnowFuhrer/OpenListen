import org.gradle.internal.os.OperatingSystem
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.desktop)
}

// Both apps share one version, which is also the one the release workflow reads.
val appVersion = Regex("versionName = \"(.+)\"")
    .find(rootProject.file("app/build.gradle.kts").readText())!!.groupValues[1]

// The app has parts that differ by system, so each package is built on its own system.
val isWindows = OperatingSystem.current().isWindows

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

val recogniser: Configuration by configurations.creating { isTransitive = false }

dependencies {
    implementation(project(":core"))
    if (isWindows) {
        implementation(compose.desktop.windows_x64)
        implementation(libs.jna)
        recogniser(libs.sherpa.onnx.windows)
    } else {
        implementation(compose.desktop.linux_x64)
        compileOnly(libs.jna)
        recogniser(libs.sherpa.onnx.linux)
    }
    implementation(compose.material3)
    implementation(libs.coroutines.swing)
    implementation(libs.jlayer) { isTransitive = false }
    implementation(libs.sherpa.onnx.jvm)
    testImplementation(kotlin("test"))
}


// Installed as plain files, because the jar would unpack them into the temporary folder at each start.
val nativeLibraries by tasks.registering(Sync::class) {
    from({ recogniser.map(::zipTree) }) {
        include("**/*.so", "**/*.dll")
        eachFile { path = "${if (isWindows) "windows" else "linux"}-x64/$name" }
    }
    includeEmptyDirs = false
    into(layout.buildDirectory.dir("native"))
}

compose.desktop {
    application {
        mainClass = "app.openlisten.desktop.MainKt"
        jvmArgs("-Dopenlisten.version=$appVersion", "-Xmx512m")
        nativeDistributions {
            packageName = if (isWindows) "OpenListen" else "openlisten"
            // HTTPS needs the first one.
            modules("jdk.crypto.ec", "jdk.unsupported")
            appResourcesRootDir.set(layout.buildDirectory.dir("native"))
            // Builds build/compose/binaries/main/msi/OpenListen-VERSION.msi.
            if (isWindows) targetFormats(TargetFormat.Msi)
            // Windows wants three numbers.
            packageVersion = (appVersion.split('.') + listOf("0", "0")).take(3).joinToString(".")
            description = "OpenListen"
            vendor = "OpenListen"
            windows {
                iconFile.set(layout.projectDirectory.file("windows/openlisten.ico"))
                // Never change this. It is how a new version finds and replaces the old one.
                upgradeUuid = "52d9e583-0b51-4241-a8a0-b293981037df"
                // Needs no administrator. It goes into LocalAppData/OpenListen, as jpackage can't
                // make such an installer for a folder inside another one.
                perUserInstall = true
                menu = true
                shortcut = true
            }
        }
    }
}

tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(nativeLibraries) }

val debFiles by tasks.registering(Sync::class) {
    val linux = layout.projectDirectory.dir("linux")
    into(layout.buildDirectory.dir("deb/files"))
    from(tasks.named("createDistributable")) { into("opt") }
    from(linux.file("openlisten.sh")) {
        into("usr/bin")
        rename { "openlisten" }
        filePermissions { unix("755") }
    }
    from(linux.file("alsa.conf")) { into("usr/share/openlisten") }
    from(linux.file("openlisten.desktop")) { into("usr/share/applications") }
    from(linux.file("openlisten.svg")) { into("usr/share/icons/hicolor/scalable/apps") }
    from(rootProject.file("LICENSE")) {
        into("usr/share/doc/openlisten")
        rename { "copyright" }
    }
}

tasks.test {
    useJUnitPlatform()
    dependsOn(nativeLibraries)
    val system = if (isWindows) "windows" else "linux"
    systemProperty("sherpa_onnx.native.path", layout.buildDirectory.dir("native/$system-x64").get().asFile.path)
}

/** Builds build/openlisten_VERSION_amd64.deb. */
tasks.register<Exec>("deb") {
    val files = debFiles.map { it.destinationDir }
    val control = layout.projectDirectory.file("linux/control").asFile
    val output = layout.buildDirectory.file("openlisten_${appVersion}_amd64.deb").get().asFile
    val version = appVersion
    dependsOn(debFiles)
    inputs.file(control)
    outputs.file(output)
    doFirst {
        val root = files.get()
        val kilobytes = root.walk().filter { it.isFile }.sumOf { it.length() } / 1024
        root.resolve("DEBIAN").mkdirs()
        root.resolve("DEBIAN/control").writeText(
            control.readText().replace("@VERSION@", version).replace("@SIZE@", "$kilobytes"),
        )
        // Whatever this computer's defaults are, only root may change installed files.
        root.walk().forEach {
            it.setReadable(true, false)
            it.setWritable(false, false)
            it.setWritable(true, true)
        }
    }
    commandLine("dpkg-deb", "--root-owner-group", "-Zxz", "--build", files.get(), output)
}
