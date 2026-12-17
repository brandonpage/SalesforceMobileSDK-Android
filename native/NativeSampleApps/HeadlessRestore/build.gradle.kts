plugins {
    id("com.android.application") apply false
    id("org.jetbrains.kotlin.android") apply false
    kotlin("plugin.serialization") version "2.3.20" apply false
    kotlin("plugin.parcelize") apply false
    kotlin("plugin.compose") version "2.3.21" apply false
    id("org.jetbrains.dokka") version "2.0.0" apply false
}
