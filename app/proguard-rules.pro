# The speech recogniser's native code looks these classes and their fields up by name.
-keep class com.k2fsa.sherpa.onnx.** { *; }

# Renaming everything would only save another 0.1 MB, and make crash reports unreadable.
-dontobfuscate
