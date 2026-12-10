import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// RV 套 RV：NestedViewportLayoutManager / NestedViewportGridLayoutManager，内层列表只布局可见部分、保持复用
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.xq.nested.layoutmanager"
    compileSdk = 37

    defaultConfig {
        minSdk = 24
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin.compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // 公开 API 里用到了 RecyclerView 的类型，用 api 传递给使用方
    api(libs.androidx.recyclerview)
}
