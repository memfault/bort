# R8 rules shared by every Bort app (Bort, UsageReporter, OTA). They apply to both the debug and
# release build types, so that the end-to-end tests exercise the same R8 output as the shipped APKs.
# App-specific rules live in each app's proguard-rules.pro.

# Shrinking and optimization do most of the work of reducing the dex size (and the memory needed
# to map it). Obfuscation adds little on top, and keeping the original names means that crash
# reports and stack traces captured by Bort stay readable without a mapping file. It also keeps
# every class name that ends up persisted (e.g. WorkManager input data, kotlinx.serialization
# class discriminators, diagnostic job names) identical to the un-shrunk builds.
-dontobfuscate

# Keep file names and line numbers in stack traces.
-keepattributes SourceFile,LineNumberTable
