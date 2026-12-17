# Debug builds still run R8 shrinking/optimization, but must stay un-obfuscated and
# preserve source file/line metadata for readable crash stack traces.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable
