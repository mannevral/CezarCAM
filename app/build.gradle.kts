plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.cezar.camera"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.cezar.camera"
        minSdk = 29
        targetSdk = 35
        versionCode = 6
        versionName = "0.6.0"
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    buildTypes {
        release {
            // Временная подпись отладочным ключом: APK ставится, но не для публикации.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    buildFeatures { compose = true }
    androidResources { noCompress += "onnx" }
    // Библиотеки QNN для DSP должны лежать в файловой системе, а не внутри APK.
    packaging { jniLibs { useLegacyPackaging = true } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
// Понятное имя файла: ставить нужно čezarcam.apk.
android.applicationVariants.all {
    val fileName = if (buildType.name == "release") "čezarcam.apk" else "čezarcam-debug.apk"
    outputs.all { (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName = fileName }
}
dependencies {
    implementation(project(":camera"))
    implementation(project(":camera_controls"))
    implementation(project(":image_pipeline"))
    implementation(project(":ai_engine"))
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.9.3")
}
