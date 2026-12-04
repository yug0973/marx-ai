-keep class ai.picovoice.** { *; }
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keep,includedescriptorclasses class com.jarvis.assistant.**$$serializer { *; }

# sherpa-onnx: JNI reads these config classes by field name.
-keep class com.k2fsa.sherpa.onnx.** { *; }
