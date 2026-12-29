# How R8 shrinks Kestrel's release build (docs/building.md, "Shrinking"). A rule that a module's own libraries need is in
# that module's consumer-rules.pro, and most AndroidX and Kotlin libraries bring their own.

# R8 only removes what nothing uses. Without renaming and without optimization, which inlines and merges code and puts
# R8's map ID in the place of each class's source file, the stack traces of Kestrel's crash and error logs name the
# source's own classes, methods, files and lines, with no mapping file.
-dontobfuscate
-dontoptimize
-keepattributes SourceFile,LineNumberTable

# Commons Compress reads zip entries compressed with Zstandard or XZ through these optional libraries, which Kestrel has
# never contained: it imports only stored and deflated entries, and unpacks its models from .tar.bz2.
-dontwarn com.github.luben.zstd.ZstdInputStream
-dontwarn org.tukaani.xz.**
