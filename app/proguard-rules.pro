# Keep Retrofit / Kotlinx Serialization models
-keepattributes *Annotation*, Signature
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
