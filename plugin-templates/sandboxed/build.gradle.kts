import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

plugins {
    kotlin("jvm") version "2.4.10"
    id("fabric-loom") version "1.18.2"
}

version = property("plugin_version")!!
group = property("maven_group")!!

base {
    archivesName.set("${property("plugin_id")}")
}

repositories {
    // Delicate itself: each release publishes it at download.delicateclient.dev/maven. mavenLocal() comes first, so a
    // build put there by `gradlew publishToMavenLocal` in the client repo wins while you work against unreleased code.
    mavenLocal()
    maven("https://download.delicateclient.dev/maven/")
    maven("https://maven.fabricmc.net/")
    mavenCentral()
}

dependencies {
    // Loom puts Minecraft on the classpath under Mojang's names; remapJar turns the plugin to the names 1.21.11 runs with.
    minecraft("com.mojang:minecraft:${property("minecraft_version")}")
    mappings(loom.officialMojangMappings())
    modImplementation("net.fabricmc:fabric-loader:${property("loader_version")}")
    modImplementation("net.fabricmc.fabric-api:fabric-api:${property("fabric_version")}")
    modImplementation("net.fabricmc:fabric-language-kotlin:${property("fabric_kotlin_version")}")

    // compileOnly: the client is already running when the plugin loads; a copy inside the jar would be a second one.
    // modCompileOnly, so Loom maps the published (intermediary) client back to the names written here.
    modCompileOnly("dev.delicate:delicate:${property("delicate_version")}")
}

kotlin {
    jvmToolchain(21)
}

tasks.withType<KotlinJvmCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
}

tasks.processResources {
    // The manifest says which version it is and which Minecraft it was built for; the client refuses another.
    val stamps = mapOf("version" to project.version, "minecraft" to project.property("minecraft_version"))
    inputs.properties(stamps)
    filesMatching("delicate.plugin.json") {
        expand(stamps)
    }
}

/**
 * Runs the client's own sandbox check on the built jar, so a call the sandbox would turn away fails the build with
 * the exact call named, instead of turning up in game. `gradlew build` runs it.
 */
val verifyPlugin =
    tasks.register<JavaExec>("verifyPlugin") {
        group = "delicate"
        description = "Checks the jar the way the client will before loading it"
        dependsOn(tasks.jar)
        classpath = sourceSets.main.get().compileClasspath
        mainClass.set("dev.delicate.plugin.verify.VerifyCli")
        args(tasks.jar.flatMap { it.archiveFile }.get().asFile.absolutePath)
        // What a sandboxed plugin may call, from the client it is checked against, for reading when a call is refused.
        val allowlist = layout.buildDirectory.file("delicate/allowlist.txt")
        outputs.file(allowlist)
        doFirst {
            val client = classpath.first { it.name.startsWith("delicate-") && it.extension == "jar" }
            copy {
                from(zipTree(client)) { include("delicate-plugin-allowlist.txt") }
                into(allowlist.get().asFile.parentFile)
                rename { "allowlist.txt" }
            }
        }
    }
tasks.named("build") { dependsOn(verifyPlugin) }

/**
 * Builds the plugin and drops it where the client reads plugins from: delicate_plugins_dir, or when that is empty
 * the delicate/plugins folder of the default Minecraft folder on this computer.
 */
tasks.register<Copy>("installPlugin") {
    group = "delicate"
    description = "Builds the plugin and copies it into Delicate's plugins folder"
    dependsOn(verifyPlugin)
    from(tasks.remapJar)
    into(
        providers
            .gradleProperty("delicate_plugins_dir")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .orElse(providers.provider { defaultPluginsDir() }),
    )
}

/** delicate/plugins in the Minecraft folder the official launcher uses on this computer. */
fun defaultPluginsDir(): String {
    val os = System.getProperty("os.name").lowercase()
    val home = System.getProperty("user.home")
    val minecraft =
        when {
            os.contains("win") -> (System.getenv("APPDATA") ?: "$home/AppData/Roaming") + "/.minecraft"
            os.contains("mac") -> "$home/Library/Application Support/minecraft"
            else -> "$home/.minecraft"
        }
    return "$minecraft/delicate/plugins"
}
