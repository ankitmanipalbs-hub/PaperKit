plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "org.paperkit.core.ocr"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    api(projects.core.common)

    implementation(libs.androidx.core.ktx)
    implementation(libs.opencv)
    implementation(libs.onnxruntime.android)
    implementation(libs.tesseract4android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
