import com.android.build.api.artifact.SingleArtifact
import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

abstract class StripInternetPermissionTask : DefaultTask() {
    @get:InputFile
    abstract val inputManifest: RegularFileProperty

    @get:OutputFile
    abstract val outputManifest: RegularFileProperty

    @TaskAction
    fun strip() {
        val original = inputManifest.get().asFile.readText()
        val internetPermissionRegex = Regex(
            """\s*<uses-permission\b[^>]*android:name="android\.permission\.INTERNET"[^>]*/>"""
        )
        val cleaned = original.replace(internetPermissionRegex, "")
        outputManifest.get().asFile.writeText(cleaned)
    }
}

android {
    namespace = "com.fluxwall.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.fluxwall.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "1.4"

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("fluxwall-debug.keystore")
            storePassword = "fluxwall123"
            keyAlias = "fluxwallkey"
            keyPassword = "fluxwall123"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
    }
}

androidComponents {
    onVariants { variant ->
        val taskName = "strip${variant.name.replaceFirstChar { it.uppercase() }}InternetPermission"
        val stripTask = tasks.register<StripInternetPermissionTask>(taskName)
        variant.artifacts
            .use(stripTask)
            .wiredWithFiles(
                StripInternetPermissionTask::inputManifest,
                StripInternetPermissionTask::outputManifest
            )
            .toTransform(SingleArtifact.MERGED_MANIFEST)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Media3 ExoPlayer for reliable hardware-accelerated Video Live Wallpaper playback
    implementation("androidx.media3:media3-exoplayer:1.5.1")

    // On-device ML Kit Subject Segmentation for 3D Depth Clock foreground extraction
    implementation("com.google.android.gms:play-services-mlkit-subject-segmentation:16.0.0-beta1")
}
