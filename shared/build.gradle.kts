import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose)
}

kotlin {
    android {
        namespace = "app.shiori.shared"
        compileSdk { version = release(37) { minorApiLevel = 1 } }
        minSdk = 26
        compilerOptions { jvmTarget = JvmTarget.JVM_17 }
        androidResources { enable = true }
    }
    jvm { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            implementation(libs.compose.material3)
            implementation(libs.compose.icons)
            implementation(libs.compose.resources)
            implementation(libs.lifecycle.viewmodel.compose)
            implementation(libs.haze)
            implementation(libs.haze.blur)
            implementation(libs.coil.compose)
            implementation(libs.sqlite.bundled)
            implementation(libs.coroutines.core)
            implementation(libs.serialization.json)
        }
        // Android and desktop both run on the JVM, so they share these implementations.
        androidMain {
            kotlin.srcDir("src/jvmShared/kotlin")
            dependencies {
                implementation(libs.okhttp)
                implementation(libs.activity.compose)
                implementation(libs.coil.okhttp)
            }
        }
        jvmMain {
            kotlin.srcDir("src/jvmShared/kotlin")
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.okhttp)
                implementation(libs.coil.okhttp)
                implementation(libs.coroutines.swing)
            }
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.compose.ui.test)
        }
    }
}

compose.resources { packageOfResClass = "app.shiori.res" }
compose.desktop { application { mainClass = "app.shiori.MainKt" } }

tasks.withType<Test>().configureEach {
    maxParallelForks = 4
    // Where the AI packs from tools/build_ai.py are, and where ScreenTour writes its pictures.
    systemProperty("shiori.packs", rootDir.resolve("packs").path)
    systemProperty("shiori.shots", layout.buildDirectory.dir("screens").get().asFile.path)
}
