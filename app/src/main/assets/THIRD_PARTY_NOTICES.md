# Third-Party Notices

PaperKit is **100% open-source** and **100% offline** (zero network permissions, zero telemetry, zero proprietary cloud SDKs).

Below are the open-source libraries, runtimes, native sub-libraries, optional models, and fonts used or supported by PaperKit.

| Component | Purpose | License | Upstream |
| :--- | :--- | :--- | :--- |
| **Kotlin & Kotlin Coroutines** | Language & asynchronous concurrency | Apache 2.0 | https://github.com/JetBrains/kotlin |
| **Jetpack Compose & Material 3** | Declarative Android UI & design system | Apache 2.0 | https://developer.android.com/jetpack/compose |
| **Material Components for Android (`com.google.android.material:material` 1.12.0)** | Material theme & resource support | Apache 2.0 | https://github.com/material-components/material-components-android |
| **AndroidX Core, Lifecycle, Activity, Navigation, ExifInterface, DocumentFile** | Platform compatibility, navigation, EXIF & SAF utilities | Apache 2.0 | https://developer.android.com/jetpack/androidx |
| **CameraX (`camera-core`, `camera-camera2`, `camera-lifecycle`, `camera-view`)** | Document & passport camera capture | Apache 2.0 (includes `libyuv`, BSD-3-Clause) | https://developer.android.com/jetpack/androidx/releases/camera |
| **Guava (`com.google.guava:guava` 27.0.1-android)** | `ListenableFuture` API compatibility for CameraX | Apache 2.0 | https://github.com/google/guava |
| **Checker Compat Qual (`org.checkerframework:checker-compat-qual` 2.5.3)** *(transitive via Guava)* | Annotation compatibility | MIT (dual-licensed GPLv2 w/ Classpath Exception) | https://github.com/typetools/checker-framework |
| **OpenCV (`org.opencv:opencv` 4.10.0)** | Edge detection, perspective warp, enhancement, inpainting, GrabCut | Apache 2.0 | https://github.com/opencv/opencv |
| **ONNX Runtime Android (`onnxruntime-android` 1.22.0)** | On-device neural inference runtime for PP-OCRv5 | MIT | https://github.com/microsoft/onnxruntime |
| **PaddleOCR PP-OCRv5 Mobile Models** *(user-imported; **not bundled** in APK)* | On-device text detection (DBNet) & recognition (English, Devanagari, Tamil, Telugu) | Apache 2.0 | https://github.com/PaddlePaddle/PaddleOCR |
| **Tesseract4Android (`cz.adaptech.tesseract4android` 4.9.0)** *(traineddata user-imported; **not bundled**)* | On-device OCR fallback (Bengali & 100+ importable scripts) | Apache 2.0 | https://github.com/adaptech-cz/Tesseract4Android |
| **Leptonica (`libleptonica.so`)** *(bundled inside Tesseract4Android)* | Image processing library for Tesseract | BSD-2-Clause | https://github.com/DanBloomberg/leptonica |
| **libjpeg / libjpeg-turbo (`libjpeg.so`)** *(bundled inside Tesseract4Android)* | JPEG codec for Tesseract/Leptonica | IJG / BSD-3-Clause | https://github.com/libjpeg-turbo/libjpeg-turbo |
| **libpng (`libpngx.so`)** *(bundled inside Tesseract4Android)* | PNG codec for Tesseract/Leptonica | libpng License | http://www.libpng.org/pub/png/libpng.html |
| **MediaPipe Tasks Vision (`tasks-vision` 0.10.21)** *(optional `selfie_segmenter.tflite` **not bundled**; GrabCut active by default)* | Optional on-device portrait segmentation with OpenCV GrabCut fallback | Apache 2.0 | https://github.com/google-ai-edge/mediapipe |
| **Protobuf JavaLite (`com.google.protobuf:protobuf-javalite` 4.26.1)** *(transitive via MediaPipe)* | Binary serialization runtime | BSD-3-Clause | https://github.com/protocolbuffers/protobuf |
| **Android DataTransport & Firebase Encoders (`datatransport:*`, `firebase-encoders*`)** *(transitive via MediaPipe `tasks-core`; **manifest permissions/services stripped**)* | Serialization encoders & transport plumbing (inactive; no Play Services / Analytics) | Apache 2.0 | https://github.com/firebase/firebase-android-sdk |
| **PdfBox-Android (`com.tom-roush:pdfbox-android` 2.0.27.0)** | PDF inspection, manipulation, text editing, & object-level compression | Apache 2.0 | https://github.com/TomRoush/PdfBox-Android |
| **Bouncy Castle (1.72)** *(transitive via PdfBox-Android; unused `pqc/**` tables excluded)* | PDF encryption/parsing support | Bouncy Castle Licence | https://www.bouncycastle.org/ |
| **Google Noto Fonts** *(**not bundled** in APK; Android system typeface / PDFBox Type1 fallback used)* | Font mapping targets for Latin, Devanagari, Tamil, Telugu, and Bengali | SIL OFL 1.1 | https://github.com/notofonts |
| **JUnit 4, Kotlinx Coroutines Test, AndroidX Test Ext JUnit, Espresso** *(test only)* | Unit and instrumentation testing | EPL 1.0 / Apache 2.0 | https://junit.org/junit4/ |

## Zero-Server Guarantee
PaperKit explicitly strips `android.permission.INTERNET`, `android.permission.ACCESS_NETWORK_STATE`, and `android.permission.ACCESS_WIFI_STATE` (along with transitive `datatransport` services/receivers) from its merged `AndroidManifest.xml` using `tools:node="remove"`. No proprietary OCR/segmentation SDKs (such as ML Kit or closed Play Services APIs) are included.
