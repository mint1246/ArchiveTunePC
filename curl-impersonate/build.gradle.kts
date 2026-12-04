plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

val hostOsName = System.getProperty("os.name").orEmpty()
val buildingForWindows = hostOsName.startsWith("Windows", ignoreCase = true)
val buildingForLinux = hostOsName.startsWith("Linux", ignoreCase = true)

val linuxOutputDir = layout.buildDirectory.dir("native/linux-x64")
val windowsOutputDir = layout.buildDirectory.dir("native/windows-x64")

val buildNativeLinux = tasks.register<Exec>("buildNativeLinux") {
    group = "build"
    description = "Downloads libcurl-impersonate (Linux x64) and compiles the flat C bridge."
    onlyIf { buildingForLinux }

    val script = layout.projectDirectory.file("native/build-linux.sh")
    val source = layout.projectDirectory.file("native/archivetune_curl_impersonate.c")
    val header = layout.projectDirectory.file("native/curl_impersonate_abi.h")
    inputs.files(script, source, header)
    outputs.dir(linuxOutputDir)

    commandLine("bash", script.asFile.absolutePath, linuxOutputDir.get().asFile.absolutePath)
}

val buildNativeWindows = tasks.register<Exec>("buildNativeWindows") {
    group = "build"
    description = "Downloads libcurl-impersonate (Windows x64) and compiles the flat C bridge."
    onlyIf { buildingForWindows }

    val script = layout.projectDirectory.file("native/build-windows.ps1")
    val source = layout.projectDirectory.file("native/archivetune_curl_impersonate.c")
    val header = layout.projectDirectory.file("native/curl_impersonate_abi.h")
    inputs.files(script, source, header)
    outputs.dir(windowsOutputDir)

    // PowerShell 7 (pwsh) sets PSModulePath to incompatible PS7 paths; if Gradle is invoked
    // indirectly under pwsh (e.g., pwsh -> cmd.exe -> gradlew.bat), Windows PowerShell 5.1
    // inherits it and fails to load built-in module functions. Clearing it lets powershell.exe
    // reconstruct its own default module path.
    environment.keys.removeIf { it.equals("PSModulePath", ignoreCase = true) }

    commandLine(
        "powershell.exe",
        "-NoProfile",
        "-ExecutionPolicy", "Bypass",
        "-File", script.asFile.absolutePath,
        "-OutputDir", windowsOutputDir.get().asFile.absolutePath,
    )
}

dependencies {
    implementation(libs.jna.platform)
    implementation(libs.coroutines.core)
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    if (buildingForLinux) {
        dependsOn(buildNativeLinux)
        inputs.dir(linuxOutputDir)
        systemProperty("archivetune.curlImpersonate.dir", linuxOutputDir.get().asFile.absolutePath)
    } else if (buildingForWindows) {
        dependsOn(buildNativeWindows)
        inputs.dir(windowsOutputDir)
        systemProperty("archivetune.curlImpersonate.dir", windowsOutputDir.get().asFile.absolutePath)
    }
    System.getProperty("archivetune.curlImpersonate.liveTests")?.let {
        systemProperty("archivetune.curlImpersonate.liveTests", it)
    }
}

tasks.register("nativeCheck") {
    group = "verification"
    description = "Builds the native curl-impersonate bridge for the host OS and runs its tests."
    if (buildingForLinux) dependsOn(buildNativeLinux)
    if (buildingForWindows) dependsOn(buildNativeWindows)
    dependsOn(tasks.test)
}
