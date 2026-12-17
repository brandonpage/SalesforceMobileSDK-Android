plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.salesforce.samples.headlessrestore"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "com.salesforce.samples.headlessrestore"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["syntheticRestoreOptIn"] = providers.gradleProperty("syntheticRestoreOptIn").getOrElse("true")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.all { it.systemProperty("harnessRoot", projectDir.absolutePath) }
}
kotlin { jvmToolchain(17) }
dependencies {
    implementation(project(":libs:SalesforceSDK"))
    implementation(libs.androidx.appcompat)
    // Expose existing runtime transitives to manifest lint, including their explicit removals.
    implementation("com.google.android.gms:play-services-auth:21.1.1") { isTransitive = false }
    implementation("androidx.profileinstaller:profileinstaller:1.4.0") { isTransitive = false }
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-intents:3.7.0")
}
