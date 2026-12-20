# NewPipeExtractor memakai refleksi & mesin JavaScript Rhino untuk membuka cipher YouTube.
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-dontwarn org.mozilla.javascript.**
-dontwarn org.mozilla.classfile.**
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**

# Model disimpan sebagai JSON lewat nama field manual: aman, tapi jaga enum Status (valueOf).
-keepclassmembers enum com.kilatdown.** { *; }

# Nama baris di stacktrace tetap terbaca untuk laporan galat
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
