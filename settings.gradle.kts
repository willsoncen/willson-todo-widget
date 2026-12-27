pluginManagement {
    repositories {
        maven { url = uri("/home/hatch/workspace/censhare/android/.m2repo") }
        google(); mavenCentral(); gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("/home/hatch/workspace/censhare/android/.m2repo") }
        google(); mavenCentral()
    }
}
rootProject.name = "WillsonTodo"
include(":app")
