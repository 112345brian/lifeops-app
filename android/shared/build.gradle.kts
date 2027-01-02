import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Code shared by the phone app (:app) and the desktop app. Both targets run on a
// JVM, so anything using java.time, HttpURLConnection or org.json lives in the
// jvmShared source set instead of being rewritten for commonMain.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

kotlin {
    android {
        namespace = "com.lifeops.briefing.shared"
        compileSdk = 37
        minSdk = 26
        withHostTest {}
        // Holds the bundled font.
        androidResources.enable = true
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    applyDefaultHierarchyTemplate()

    sourceSets {
        val jvmSharedMain = create("jvmSharedMain") { dependsOn(commonMain.get()) }
        val jvmSharedTest = create("jvmSharedTest") { dependsOn(commonTest.get()) }
        getByName("androidMain").dependsOn(jvmSharedMain)
        getByName("desktopMain").dependsOn(jvmSharedMain)
        getByName("desktopTest").dependsOn(jvmSharedTest)

        // The shared screens. Both targets need them on the compile classpath.
        commonMain.dependencies {
            api(compose.runtime)
            api(compose.foundation)
            api(compose.material3)
            api(compose.ui)
            // The same add icon on the calendar's button as on the other pages'.
            implementation("org.jetbrains.compose.material:material-icons-core:1.7.3")
            // Long-press drag to reorder a lazy list, on both platforms.
            api("sh.calvin.reorderable:reorderable:3.1.0")
            // Refresh runs off the screen and reports through a StateFlow.
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        }
        // Runs the user's routine and hours scripts, all JavaScript.
        jvmSharedMain.dependencies {
            implementation("io.github.dokar3:quickjs-kt:1.1.4")
            // Reads the computer's widgets.yaml.
            implementation("org.snakeyaml:snakeyaml-engine:2.9")
        }
        // Encrypts what is synced (SyncCrypto.kt). Android stays on the version
        // security-crypto already brings, which holds the stored tokens.
        getByName("androidMain").dependencies {
            implementation("com.google.crypto.tink:tink-android:1.8.0")
        }
        getByName("desktopMain").resources.srcDir("src/androidMain/res")
        getByName("desktopMain").dependencies {
            // Android has org.json built in; desktop needs the artifact.
            implementation("org.json:json:20250517")
            implementation("com.google.crypto.tink:tink:1.24.0")
        }
        getByName("androidHostTest") {
            dependsOn(jvmSharedTest)
            dependencies {
                implementation("org.robolectric:robolectric:4.16.1")
                // Android's own org.json is a stub in host tests.
                implementation("org.json:json:20250517")
            }
        }
        jvmSharedTest.dependencies {
            implementation("junit:junit:4.13.2")
        }
    }
}
