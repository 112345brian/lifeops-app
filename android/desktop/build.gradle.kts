import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The desktop app: a viewer for the phone's snapshot that can also tick off
// tasks. It depends on :shared only. The phone's automatic writers (chore, gym
// and YNAB cycles) live in :app, which this module must never depend on.
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material:material-icons-core:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.json:json:20250517")
    // Windows DPAPI, to keep the FlowSavvy token encrypted at rest.
    implementation("net.java.dev.jna:jna-platform:5.17.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation(compose.desktop.uiTestJUnit4)
}

// The Firebase project id and API key from the phone app's gitignored config, so
// both sides talk to the same project. A build without that file has sync off.
val firebaseConfig = tasks.register("firebaseConfig") {
    val source = rootProject.file("app/google-services.json")
    val target = layout.buildDirectory.dir("generated/firebase")
    inputs.files(source).optional()
    outputs.dir(target)
    doLast {
        val directory = target.get().asFile
        directory.deleteRecursively()
        directory.mkdirs()
        if (!source.isFile) return@doLast
        val json = groovy.json.JsonSlurper().parse(source) as Map<*, *>
        val project = (json["project_info"] as Map<*, *>)["project_id"]
        val client = (json["client"] as List<*>).first() as Map<*, *>
        val key = ((client["api_key"] as List<*>).first() as Map<*, *>)["current_key"]
        directory.resolve("firebase.properties").writeText("projectId=$project\napiKey=$key\n")
    }
}
sourceSets.main { resources.srcDir(firebaseConfig) }

// The MCP server's jars in one folder, so it can be launched with plain java.
tasks.register<Sync>("mcpInstall") {
    from(tasks.named("jar"))
    from(configurations.named("runtimeClasspath"))
    into(layout.buildDirectory.dir("mcp/lib"))
}

compose.desktop {
    application {
        mainClass = "com.lifeops.desktop.MainKt"
        // `createDistributable` makes an app folder (LifeOps.app on a Mac) with its own Java.
        nativeDistributions {
            packageName = "LifeOps"
            packageVersion = "1.0.0"
            includeAllModules = true
        }
    }
}
