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
}

// The MCP server's jars in one folder, so it can be launched with plain java.
tasks.register<Sync>("mcpInstall") {
    from(tasks.named("jar"))
    from(configurations.named("runtimeClasspath"))
    into(layout.buildDirectory.dir("mcp/lib"))
}

compose.desktop {
    application {
        mainClass = "com.lifeops.desktop.MainKt"
    }
}
