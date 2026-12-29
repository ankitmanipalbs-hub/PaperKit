# PaperKit

**PaperKit** is a 100% offline, zero-server, open-source Android toolkit for documents, PDFs, passport photos, and image preparation.

> **Privacy Proof:** `android.permission.INTERNET`, `android.permission.ACCESS_NETWORK_STATE`, and `android.permission.ACCESS_WIFI_STATE` are explicitly stripped from the merged manifest (`tools:node="remove"`). Every computation runs locally on your device.

## 5 Tools in One App
1. **Doc Scanner** — Camera capture, auto edge detection, perspective warp, CamScanner-style enhancement filters, multi-page PDF export, and offline OCR (user-imported PP-OCRv5 / Tesseract packs).
2. **Passport Studio** — Preset ID/passport dimensions, offline portrait background removal (OpenCV GrabCut active; optional MediaPipe `selfie_segmenter.tflite` supported when bundled), solid background fill, and printable sheet layouts (`4×6"`, `5×7"`, `A4`, `A5`, `Letter`, `Legal`, custom mm) with cut guides.
3. **PDF Compressor** — Object-level PDF compression preserving vector text & selectability, preset levels (`Low`, `Recommended`, `Extreme`), custom DPI/quality/grayscale, and target file-size search.
4. **PDF Editor** — Page merge, split, reorder, rotate, delete, annotations (ink, highlight, redact, text, image), and smart font-matched text replacement with Indic script detection (Latin, Devanagari, Tamil, Telugu, Bengali; uses system/PDFBox fallback fonts unless Noto TTFs are bundled).
5. **Photo Tools** — Target-KB/MB image compression, format conversion (`JPEG`, `PNG`, `WebP`), resizing, crop/rotate/flip/straighten, and EXIF stripping.

## Module Architecture
- `:app` — Application shell, navigation, Home, Settings, Licenses & Privacy Proof
- `:core:common` — Unit conversion, storage/MediaStore helpers, script detection, recent files store, dispatchers, OCR pack models
- `:core:designsystem` — Material 3 PaperKit theme & reusable Compose components
- `:core:imaging` — OpenCV & MediaPipe imaging, edge detection, enhancement, compression, inpainting, passport segmentation, sheet layouts
- `:core:ocr` — PaddleOCR PP-OCRv5 (ONNX Runtime) & Tesseract4Android fallback with CTC decoding & pack manager
- `:core:pdf` — PdfBox-Android & PdfRenderer pooling, page operations, object-level compression, font matching, Indic shaping, edit session
- `:feature:scanner`, `:feature:passport`, `:feature:pdfcompress`, `:feature:pdfeditor`, `:feature:phototools`

## Build
```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
export ANDROID_HOME=/opt/android-sdk
./gradlew testDebugUnitTest assembleDebug :app:lintDebug
```

## License
Apache License 2.0 — see [LICENSE](LICENSE) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
