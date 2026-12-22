# Media3 / Compose ship their own consumer rules; these only silence optional-class warnings.
-dontwarn org.checkerframework.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-keep class com.example.glassplayer.OutlinedSubtitleView { *; }
