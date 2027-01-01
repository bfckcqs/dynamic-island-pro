plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.island.live"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.island.live"
        // TYPE_APPLICATION_OVERLAY 需要 API 26+；WindowManager 悬浮窗方案不依赖无障碍服务
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            // 本项目不使用反射 / 序列化框架，关闭混淆保证 release 包行为与 debug 完全一致
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        // 设置页用传统 XML 布局，悬浮窗用自绘 View，不启用 Compose / ViewBinding，保持 APK 轻量
        compose = false
        viewBinding = false
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    // 2.8.x 起 lifecycle 为 KMP 结构，-ktx 会按 Gradle Metadata 解析到 android 变体
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.6")
    // OkHttp WebSocket 客户端（含连接池与失败回调），4.12.0 为 Kotlin 稳定版
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
