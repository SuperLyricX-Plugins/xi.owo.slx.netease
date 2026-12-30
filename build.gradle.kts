import com.android.build.api.artifact.SingleArtifact
import groovy.json.JsonSlurper
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    id("com.android.library") version "9.5.3"
    id("org.jetbrains.kotlin.jvm") version "2.5.0" apply false
}

android {
    namespace = "xi.owo.slx.netease"
    compileSdk = 36

    defaultConfig {
        minSdk = 30
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    // Provided by SuperLyricX host at runtime (never bundled into .slxp)
    compileOnly("com.github.HChenX:SuperLyricX:1.0.0")
    compileOnly("com.github.HChenX.HookTool:hooktool-kt:4.0.0")
    compileOnly("com.github.HChenX.HookTool:hooktool-xposed:4.0.0")
    compileOnly("io.github.libxposed:api:102.0.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("com.github.HChenX:SuperLyricX:1.0.0")
}

abstract class PackageSlxpTask : DefaultTask() {
    @get:InputFile
    abstract val manifestFile: RegularFileProperty

    @get:InputFile
    abstract val aarFile: RegularFileProperty

    @get:InputFile
    abstract val iconFile: RegularFileProperty

    @get:Input
    abstract val sdkDirPath: Property<String>

    @get:Input
    abstract val minApi: Property<Int>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun packageArchive() {
        val manifestText = manifestFile.get().asFile.readText(Charsets.UTF_8)
        @Suppress("UNCHECKED_CAST")
        val manifestMap = JsonSlurper().parseText(manifestText) as Map<String, Any?>
        val pluginId = (manifestMap["id"] as? String)?.trim()
            ?: error("manifest.json missing 'id'")
        val version = (manifestMap["version"] as? String)?.trim()
            ?: error("manifest.json missing 'version'")

        val sdkDir = File(sdkDirPath.get())
        val buildToolsDir = File(sdkDir, "build-tools")
        val latestTools = buildToolsDir.listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }
            ?: error("No Android build-tools found under ${buildToolsDir.absolutePath}")
        val isWin = System.getProperty("os.name").lowercase().contains("win")
        val d8Exe = File(latestTools, if (isWin) "d8.bat" else "d8")
        require(d8Exe.isFile) { "d8 tool not found at ${d8Exe.absolutePath}" }

        val workDir = temporaryDir.apply {
            deleteRecursively()
            mkdirs()
        }
        val classesJar = File(workDir, "classes.jar")
        ZipFile(aarFile.get().asFile).use { zip ->
            val entry = zip.getEntry("classes.jar") ?: error("AAR missing classes.jar")
            zip.getInputStream(entry).use { input ->
                classesJar.outputStream().use { output -> input.copyTo(output) }
            }
        }

        val dexDir = File(workDir, "dex").apply { mkdirs() }
        val cmd = listOf(
            d8Exe.absolutePath,
            "--release",
            "--min-api",
            minApi.get().toString(),
            "--output",
            dexDir.absolutePath,
            classesJar.absolutePath,
        )
        val process = ProcessBuilder(cmd)
            .redirectErrorStream(true)
            .start()
        val toolOutput = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()
        if (exitCode != 0) {
            error("d8 failed (exit=$exitCode):\n$toolOutput")
        }

        val entries = linkedMapOf<String, ByteArray>()
        entries["manifest.json"] = manifestText.toByteArray(Charsets.UTF_8)

        val dexFiles = dexDir.listFiles { f -> f.isFile && f.name.endsWith(".dex") }
            ?.sortedBy { if (it.name == "classes.dex") 0 else 1 }
            .orEmpty()
        require(dexFiles.isNotEmpty()) { "d8 produced no .dex files" }
        for (dex in dexFiles) {
            entries[dex.name] = dex.readBytes()
        }

        entries["icon.png"] = iconFile.get().asFile.readBytes()

        val checksums = buildString {
            for ((path, bytes) in entries) {
                append(sha256Hex(bytes)).append("  ").append(path).append('\n')
            }
        }
        entries["META-INF/SHA256SUMS"] = checksums.toByteArray(Charsets.UTF_8)

        val outRoot = outputDir.get().asFile.apply { mkdirs() }
        val slxpFile = File(outRoot, "$pluginId-v$version.slxp")
        ZipOutputStream(slxpFile.outputStream()).use { zos ->
            for ((path, bytes) in entries) {
                zos.putNextEntry(ZipEntry(path).apply { time = 0L })
                zos.write(bytes)
                zos.closeEntry()
            }
        }

        val archiveSha = sha256Hex(slxpFile.readBytes())
        File(outRoot, "${slxpFile.name}.sha256").writeText("$archiveSha  ${slxpFile.name}\n", Charsets.UTF_8)

        logger.lifecycle("Packaged .slxp plugin: ${slxpFile.absolutePath}")
        logger.lifecycle("Size: ${slxpFile.length()} bytes")
        logger.lifecycle("SHA-256: $archiveSha")
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

val packageSlxp = tasks.register<PackageSlxpTask>("packageSlxp") {
    group = "build"
    description = "Compiles plugin bytecode with d8 and packages a .slxp archive with SHA-256 checksums."

    manifestFile.set(layout.projectDirectory.file("slxp-plugin-manifest.json"))
    iconFile.set(layout.projectDirectory.file("icon.png"))
    sdkDirPath.set(androidComponents.sdkComponents.sdkDirectory.map { it.asFile.absolutePath })
    minApi.set(30)
    outputDir.set(layout.buildDirectory.dir("outputs/slxp"))
}

// A .slxp only consumes classes.jar from the release library.
androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    val aar = variant.artifacts.get(SingleArtifact.AAR)
    packageSlxp.configure { aarFile.set(aar) }
}

abstract class PluginLicenseHeaderTask : DefaultTask() {
    companion object {
        private val EXISTING_LICENSE_BLOCK = Regex(
            """\A(?:\uFEFF)?/\*[\s\S]*?(?:SPDX-License-Identifier|Copyright\s*\([cC]\))[\s\S]*?\*/[ \t]*\r?\n+""",
        )
    }

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceFiles: ConfigurableFileCollection

    @get:Input
    abstract val headerText: Property<String>

    @get:Input
    abstract val checkOnly: Property<Boolean>

    @TaskAction
    fun run() {
        val canonicalHeader = headerText.get().replace("\r\n", "\n").trimEnd()
        val isCheckOnly = checkOnly.get()
        val files = sourceFiles.files.filter { it.isFile }.sortedBy { it.path }

        val violations = mutableListOf<File>()
        var updatedCount = 0

        for (file in files) {
            val raw = file.readText(Charsets.UTF_8)
            val lineSep = if (raw.contains("\r\n")) "\r\n" else "\n"
            val normalized = raw.removePrefix("\uFEFF").replace("\r\n", "\n")

            if (normalized.startsWith("$canonicalHeader\n\n")) {
                continue
            }
            if (isCheckOnly) {
                violations.add(file)
                continue
            }
            val body = EXISTING_LICENSE_BLOCK.replaceFirst(normalized, "").trimStart('\n')
            val newContent = "$canonicalHeader\n\n$body".replace("\n", lineSep)
            file.writeText(newContent, Charsets.UTF_8)
            updatedCount++
        }

        if (isCheckOnly) {
            if (violations.isNotEmpty()) {
                val list = violations.joinToString("\n") { "  - ${it.path}" }
                throw GradleException(
                    "Missing or mismatched license header in ${violations.size} file(s):\n$list\n" +
                        "Run './gradlew applyLicenseHeaders' to add or update headers automatically.",
                )
            }
            logger.lifecycle("Verified license headers on ${files.size} source file(s).")
        } else {
            logger.lifecycle("Updated license headers on $updatedCount / ${files.size} source file(s).")
        }
    }
}

private val defaultTemplateLicenseHeader = """
/*
 * Copyright (c) 2026 HChenX
 *
 * Licensed under the MIT License. See LICENSE in the project root for details.
 *
 * SPDX-License-Identifier: MIT
 */
""".trimIndent()

val pluginSourceFiles = fileTree(layout.projectDirectory.dir("src")) {
    include("**/*.kt", "**/*.java")
}

val applyLicenseHeadersTask = tasks.register<PluginLicenseHeaderTask>("applyLicenseHeaders") {
    group = "formatting"
    description = "Automatically adds or updates SPDX copyright headers on plugin Java/Kotlin sources."
    sourceFiles.from(pluginSourceFiles)
    headerText.set(defaultTemplateLicenseHeader)
    checkOnly.set(false)
}

val checkLicenseHeadersTask = tasks.register<PluginLicenseHeaderTask>("checkLicenseHeaders") {
    group = "verification"
    description = "Verifies that plugin Java/Kotlin sources carry the expected SPDX copyright header."
    mustRunAfter(applyLicenseHeadersTask)
    sourceFiles.from(pluginSourceFiles)
    headerText.set(defaultTemplateLicenseHeader)
    checkOnly.set(true)
}

tasks.matching { it.name == "check" }.configureEach {
    dependsOn(checkLicenseHeadersTask)
}
