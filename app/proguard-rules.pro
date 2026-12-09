# ---- Shizuku user service: started by class name through reflection, must keep its exact shape
-keep class com.autoanswer.recorder.shizuku.** { *; }
-keep class com.autoanswer.recorder.ICallAudioService { *; }
-keep class com.autoanswer.recorder.ICallAudioService$Stub { *; }
-keep class com.autoanswer.recorder.ICallAudioService$Stub$Proxy { *; }

# ---- libraries that talk to hidden / privileged APIs
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-keep class org.lsposed.hiddenapibypass.** { *; }
-dontwarn rikka.**
-dontwarn moe.shizuku.**
-dontwarn org.lsposed.**
-dontwarn android.**
-dontwarn com.android.**

# ---- keep readable stack traces in the in-app log
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ---- the build must never fail on classes that only exist on some Android versions / in privileged code paths
-dontwarn **
