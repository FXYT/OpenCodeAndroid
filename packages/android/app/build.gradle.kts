import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ai.opencode.android"
    compileSdk = 36
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "ai.opencode.android"
        minSdk = 26
        targetSdk = 36
        versionCode = 10
        versionName = "2.5.0"
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/native/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        jniLibs {
            // The engine and ripgrep ship as executables inside nativeLibraryDir
            // and are exec()'d by the engine service; they must exist as real
            // files on disk, not be compressed inside the APK.
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf("META-INF/*.version", "kotlin-tooling-metadata.json")
        }
    }

    buildTypes {
        release {
            // R8 removes unused code and renames the remaining app classes.
            // The engine is a prebuilt ELF and is unaffected.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

