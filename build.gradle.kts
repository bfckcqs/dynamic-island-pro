// 插件版本集中声明，app 模块只 apply 不写版本，避免多模块版本漂移。
// AGP 8.7.3 要求 Gradle 8.9+ 与 JDK 17；Kotlin 2.0.21 与本项目使用的协程 / OkHttp 完全兼容。
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
}
