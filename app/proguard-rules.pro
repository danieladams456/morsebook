# Protobuf Lite looks up these fields by name in generated message info.
-keepclassmembers class morsebook.v1.** extends com.google.protobuf.GeneratedMessageLite {
    <fields>;
}
