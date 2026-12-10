import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Compose 版连贯滚动容器 ConsecutiveColumn：多个可滚动子组件（LazyColumn、网格、瀑布流、verticalScroll）像一个整体一样连续滚动
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.xq.nested.consecutive.compose"
    compileSdk = 37

    defaultConfig {
        minSdk = 24
    }

    buildFeatures {
        compose = true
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
    val bom = platform(libs.compose.bom)
    api(bom)
    api(libs.compose.foundation)
    api(libs.compose.ui)

    testImplementation(bom)
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    // createComposeRule 需要的空 Activity
    debugImplementation(libs.compose.ui.test.manifest)
}
