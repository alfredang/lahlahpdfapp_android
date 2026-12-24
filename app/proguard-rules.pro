# PDFBox looks up fonts, filters and security handlers by class.
-keep class com.tom_roush.pdfbox.pdmodel.encryption.** { *; }
-keep class com.tom_roush.pdfbox.filter.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
# Optional JPEG 2000 decoder that the app does not include.
-dontwarn com.gemalto.jp2.**
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
