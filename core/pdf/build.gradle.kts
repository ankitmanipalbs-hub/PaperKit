plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "org.paperkit.core.pdf"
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
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    api(projects.core.common)

    implementation(libs.androidx.core.ktx)
    api(libs.pdfbox.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Expose pdfbox-android's Standard14 AFM/glyphlist/cmap assets on the JVM unit-test classpath
// so PDType1Font and PdfTextInspector run identically in headless unit tests.
val pdfBoxTestAar by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}
dependencies {
    pdfBoxTestAar(libs.pdfbox.android)
}

val pdfBoxTestAssetsDir = layout.buildDirectory.dir("generated/testPdfBoxAssets")
val extractPdfBoxTestAssets by tasks.registering(Copy::class) {
    from(pdfBoxTestAar.elements.map { set -> set.map { zipTree(it.asFile) } }) {
        include("assets/**")
        eachFile {
            relativePath = RelativePath(true, *relativePath.segments.drop(1).toTypedArray())
        }
        includeEmptyDirs = false
    }
    into(pdfBoxTestAssetsDir)
}

val pdfBoxTestAssetsJar by tasks.registering(Jar::class) {
    dependsOn(extractPdfBoxTestAssets)
    archiveFileName.set("pdfbox-test-assets.jar")
    destinationDirectory.set(layout.buildDirectory.dir("generated/testPdfBoxAssetsJar"))
    from(pdfBoxTestAssetsDir)
}

dependencies {
    testRuntimeOnly(files(pdfBoxTestAssetsJar))
}

