import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// 连贯滚动容器 ConsecutiveLayout：多个可滚动子控件像一个整体一样连续滚动，惯性一条轨迹
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.xq.nested.consecutive"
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

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    // 识别和驱动 RecyclerView / NestedScrollView（NestedScrollView 来自 core，随 recyclerview 传递）
    api(libs.androidx.recyclerview)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
