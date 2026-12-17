pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
    versionCatalogs { create("libs") { from(files("../../../gradle/libs.versions.toml")) } }
}
rootProject.name = "HeadlessRestore"
include(":app")
include(":libs:SalesforceSDK", ":libs:SalesforceAnalytics")
project(":libs").projectDir = file("../../../libs")
project(":libs:SalesforceSDK").projectDir = file("../../../libs/SalesforceSDK")
project(":libs:SalesforceAnalytics").projectDir = file("../../../libs/SalesforceAnalytics")
