rootProject.name = "NestedRvDemo"

pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

include(":app")
// 两套嵌套滑动方案，各自独立，互不依赖
include(":nested-layoutmanager")      // RV 套 RV：内层列表也能复用的 LayoutManager
include(":nested-consecutive")   // 连贯滚动容器 ConsecutiveLayout
include(":nested-consecutive-compose")   // Compose 版连贯滚动容器 ConsecutiveColumn
