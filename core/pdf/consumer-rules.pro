# Consumer ProGuard / R8 keep rules for :core:pdf (PdfBox-Android + FontBox + BouncyCastle)
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
