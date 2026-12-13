pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        // Mirrors for resilience against upstream outages
        maven("https://mirrors.tuna.tsinghua.edu.cn/maven-central/")
        maven("https://maven.aliyun.com/repository/central/")
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://mirrors.tuna.tsinghua.edu.cn/maven-central/")
        maven("https://maven.aliyun.com/repository/central/")
    }
}
rootProject.name = "ShareHop"
include(":app", ":core", ":transfer", ":smb")
