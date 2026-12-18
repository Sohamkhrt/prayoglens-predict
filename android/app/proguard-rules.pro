# Keep kotlinx.serialization generated serializers for contract classes.
-keepattributes *Annotation*, InnerClasses
-keep,includedescriptorclasses class com.prayoglens.**$$serializer { *; }
-keepclassmembers class com.prayoglens.** { *** Companion; }
