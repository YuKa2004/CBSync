import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.cbsync.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cbsync.app"
        minSdk = 31
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

val sherpaOnnxVersion = "2.0.4"
val sherpaOnnxAar = layout.projectDirectory.file("libs/sherpa-onnx-$sherpaOnnxVersion.aar")

val downloadSherpaOnnx by tasks.registering {
    description = "Downloads the Sherpa-ONNX Android runtime AAR if it is missing"
    group = "dependencies"
    val aarFile = sherpaOnnxAar.asFile
    outputs.file(aarFile)
    onlyIf { !aarFile.exists() }
    doLast {
        aarFile.parentFile.mkdirs()
        val tempFile = File(aarFile.parentFile, "${aarFile.name}.part")
        val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/" +
            "v$sherpaOnnxVersion/sherpa-onnx-$sherpaOnnxVersion.aar"
        logger.lifecycle("Downloading $url -> ${aarFile.absolutePath}")
        URI(url).toURL().openStream().use { input ->
            tempFile.outputStream().use { output -> input.copyTo(output) }
        }
        if (!tempFile.renameTo(aarFile)) {
            tempFile.copyTo(aarFile, overwrite = true)
            tempFile.delete()
        }
    }
}

tasks.named("preBuild") {
    dependsOn(downloadSherpaOnnx)
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // Sherpa-ONNX offline TTS runtime (download task above fetches it if missing;
    // voice model weights are supplied by the user in app files and never bundled)
    implementation(files(sherpaOnnxAar))
    debugImplementation("androidx.compose.ui:ui-tooling")
}
