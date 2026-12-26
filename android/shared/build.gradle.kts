import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Code shared by the phone app (:app) and the desktop app. Both targets run on a
// JVM, so anything using java.time, HttpURLConnection or org.json lives in the
// jvmShared source set instead of being rewritten for commonMain.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    android {
        namespace = "com.lifeops.briefing.shared"
        compileSdk = 37
        minSdk = 26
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

        jvmSharedTest.dependencies {
            implementation("junit:junit:4.13.2")
        }
    }
}
