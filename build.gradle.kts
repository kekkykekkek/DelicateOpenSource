import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

plugins {
    kotlin("jvm") version "2.4.10"
    id("fabric-loom") version "1.18.2"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.4.10"
    id("org.jlleitschuh.gradle.ktlint") version "14.2.0"
    id("org.jetbrains.dokka") version "2.3.1"
    `maven-publish`
}

version = property("mod_version")!!
group = property("maven_group")!!

base {
    archivesName.set(property("archives_base_name") as String)
}

// DevAuth Neo signs the dev client in to a real Microsoft account; see gradle.properties.
val devAuthEnabled = (findProperty("devauth_enabled") as String?)?.toBoolean() ?: false
val devAuthAccount = (findProperty("devauth_account") as String?)?.takeIf { it.isNotBlank() }
val devAuthFlow = (findProperty("devauth_flow") as String?)?.takeIf { it.isNotBlank() }

loom {
    // Kotlin mixins get no annotation-processor refmap, so let tiny-remapper rewrite the mixin target strings
    // (method names, @At targets) to intermediary when remapJar builds the shipping jar.
    mixin {
        useLegacyMixinAp.set(false)
    }
    accessWidenerPath.set(file("src/main/resources/delicate.accesswidener"))

    runs {
        named("client") {
            systemProperties.put("devauth.enabled", if (devAuthEnabled) "1" else "0")
            devAuthFlow?.let { systemProperties.put("devauth.microsoft.oauth2.grant-flow", it) }
            devAuthAccount?.let { systemProperties.put("devauth.account", it) }
        }
    }
}

repositories {
    maven("https://maven.fabricmc.net/")
    mavenCentral()
}

dependencies {
    minecraft("com.mojang:minecraft:${property("minecraft_version")}")
    mappings(loom.officialMojangMappings())
    modImplementation("net.fabricmc:fabric-loader:${property("loader_version")}")
    modImplementation("net.fabricmc.fabric-api:fabric-api:${property("fabric_version")}")
    // Not bundled: players install Fabric Language Kotlin themselves.
    modImplementation("net.fabricmc:fabric-language-kotlin:${property("fabric_kotlin_version")}")
    implementation(kotlin("stdlib-jdk8"))

    // Dev-environment only: never shipped in the built jar. Added only when switched on, since a DevAuth Neo built for
    // another Minecraft version fails the whole build.
    if (devAuthEnabled) localRuntime("net.litetex.mcm:dev-auth-neo:${property("dev_auth_neo_version")}")

    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

// Client game tests run a real client and world. They live in their own source set and mod, so nothing of them ships.
fabricApi {
    configureTests {
        createSourceSet.set(true)
        modId.set("delicate-gametest")
        enableGameTests.set(false)
        enableClientGameTests.set(true)
        eula.set(true)
    }
}

tasks.processResources {
    inputs.property("version", project.version)
    filteringCharset = "UTF-8"

    filesMatching("fabric.mod.json") {
        expand(mapOf("version" to project.version))
    }
}

tasks.jar {
    from("LICENSE", "THIRD_PARTY.md")
}

configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
    version.set("1.8.0")
}

// The sandboxed sample plugins from the tests, built into the dev client's plugin folder, where they ask for approval.
val examplePlugins =
    mapOf("hello-plugin" to "hello", "marker" to "marker", "hello-hud" to "hudtext", "nearby" to "nearby", "nopush" to "nopush")
val examplePluginJars =
    examplePlugins.map { (jar, pkg) ->
        tasks.register<Jar>("examplePlugin-$jar") {
            archiveFileName.set("$jar.jar")
            destinationDirectory.set(layout.projectDirectory.dir("run/delicate/plugins"))
            from(
                sourceSets.test
                    .get()
                    .output.classesDirs,
            ) { include("com/example/$pkg/**") }
            from(if (pkg == "hello") "src/test/resources/example-plugin" else "src/test/resources/example-$pkg")
        }
    }
tasks.register("examplePlugin") { dependsOn(examplePluginJars) }

tasks.register("installGitHooks") {
    doLast {
        val hooksDir = rootProject.file(".git/hooks")
        // Absent when the source was downloaded as a zip.
        if (!hooksDir.isDirectory) return@doLast
        val preCommit = rootProject.file("scripts/pre-commit")
        if (preCommit.exists()) {
            preCommit.copyTo(hooksDir.resolve("pre-commit"), overwrite = true).setExecutable(true)
        }
    }
}

tasks.named("ktlintCheck") {
    dependsOn("installGitHooks")
}

// DevAuth Neo prompts on the console (e.g. for an account name when none is configured).
tasks.withType<JavaExec>().matching { it.name in setOf("runClient", "runServer") }.configureEach {
    standardInput = System.`in`
}

kotlin {
    jvmToolchain(25)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
}

tasks.withType<KotlinJvmCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
        // Check calls against Java 21's library too: jvmTarget alone lets a Java 25-only method through, which
        // then fails on the Java 21 that runs 1.21.11.
        freeCompilerArgs.add("-Xjdk-release=21")
    }
}

// The source files of the stable plugin API (see docs/PLUGINS.md), for the sources jar and the API reference.
val pluginApiFiles =
    listOf(
        // The public part of the plugin package, without the loader, approvals and sandbox.
        "dev/delicate/plugin/DelicatePlugin.kt",
        "dev/delicate/plugin/Delicate.kt",
        "dev/delicate/plugin/PluginApi.kt",
        "dev/delicate/plugin/PluginInfo.kt",
        "dev/delicate/plugin/api/**",
        "dev/delicate/module/Module.kt",
        "dev/delicate/module/setting/**",
        "dev/delicate/event/EventBus.kt",
        "dev/delicate/event/events/**",
        "dev/delicate/command/Command.kt",
        "dev/delicate/command/CommandManager.kt",
        "dev/delicate/hud/HudPart.kt",
        "dev/delicate/render/Render2D.kt",
        "dev/delicate/render/RenderHelper.kt",
        "dev/delicate/gui/font/**",
    )

val pluginApiSources =
    tasks.register<Jar>("pluginApiSources") {
        archiveClassifier.set("sources")
        from("src/main/kotlin") { include(pluginApiFiles) }
    }

// The plugin API reference, served at docs.delicateclient.dev/<minecraft version>/. Dokka reads the whole client so
// every type resolves, but documents only the API files.
dokka {
    // Lower case: Dokka writes the module name into every URL, with a dash before each capital.
    moduleName.set("delicate")
    moduleVersion.set("${project.version}+${property("minecraft_version")}")
    dokkaPublications.html {
        outputDirectory.set(layout.buildDirectory.dir("dokka-api"))
    }
    pluginsConfiguration.html {
        customStyleSheets.from("docs/dokka/logo-styles.css")
        customAssets.from("docs/dokka/delicate-logo.svg", "docs/dokka/logo-icon.svg")
        footerMessage.set("Delicate Client plugin API")
        // The page that lists every Minecraft version's reference.
        homepageLink.set("https://docs.delicateclient.dev/")
    }
    dokkaSourceSets.configureEach {
        if (name != "main") {
            suppress.set(true)
        }
        suppressedFiles.from(fileTree("src/main/kotlin") { exclude(pluginApiFiles) })
        documentedVisibilities(
            org.jetbrains.dokka.gradle.engine.parameters.VisibilityModifier.Public,
            org.jetbrains.dokka.gradle.engine.parameters.VisibilityModifier.Protected,
        )
        skipEmptyPackages.set(true)
    }
}

// Plugins compile against this jar. `gradlew publishToMavenLocal` puts it in ~/.m2, where the plugin templates look
// first; publishReleasePublicationToReleaseRepository writes the same layout to build/maven-release for hosting.
publishing {
    publications {
        create<MavenPublication>("release") {
            artifactId = base.archivesName.get()
            version = "${project.version}+${property("minecraft_version")}"
            artifact(tasks.remapJar)
            artifact(pluginApiSources)
        }
    }
    repositories {
        maven {
            name = "release"
            url = uri(layout.buildDirectory.dir("maven-release"))
        }
    }
}
