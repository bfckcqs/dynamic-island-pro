# OkHttp 可选平台类在 Android 上不存在，关闭相关警告即可
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
# 保留协议模型字段名（org.json 手动读写，不依赖反射，仅作保险）
-keep class com.island.live.domain.** { *; }
