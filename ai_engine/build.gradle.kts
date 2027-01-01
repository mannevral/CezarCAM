plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.cezar.camera.ai"
    compileSdk = 35
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    api(project(":image_pipeline"))
    api("com.microsoft.onnxruntime:onnxruntime-android-qnn:1.22.0")
}

// Модели не хранятся в репозитории: сборка скачивает их сама, чтобы APK не получился без ИИ.
val modelFiles = listOf(
    "realesr-general-x4v3.onnx", "realesr-general-wdn-x4v3.onnx", "scunet-real-psnr.onnx",
    "realesrgan-x2plus.onnx",
    "pphumanseg.onnx", "yunet.onnx",
).map { file("src/main/assets/models/$it") }

val fetchModels = tasks.register<Exec>("fetchModels") {
    onlyIf { modelFiles.any { !it.exists() } }
    val python = if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3"
    commandLine(python, rootProject.file("tools/prepare_models.py").absolutePath)
    doLast {
        val missing = modelFiles.filter { !it.exists() }.map { it.name }
        if (missing.isNotEmpty()) throw GradleException("Не получены модели: $missing")
    }
}
tasks.named("preBuild") { dependsOn(fetchModels) }
