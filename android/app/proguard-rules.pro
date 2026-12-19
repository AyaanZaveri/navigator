# r8 rules for the release and profiling builds. libraries ship their own consumer rules
# (kotlinx.serialization, media3, coil, ml kit); these cover only what they leave out.

# keep line numbers so crash reports from testers point at real lines.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ml kit (ask navigator) finds its components through firebase's ComponentDiscovery, which builds
# each registrar by reflection; r8 dropped CommonComponentRegistrar's constructor without this.
-keep class * implements com.google.firebase.components.ComponentRegistrar { public <init>(); }
