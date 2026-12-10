plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    // 固定 AGP 内置 Kotlin 使用的 KGP 版本，与本机其他项目一致
    alias(libs.plugins.kotlin.jvm) apply false
}
