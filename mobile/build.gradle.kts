plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.5.0" apply false
}

// The build output is in the same cache folder as the desktop's (non-English letters in the project path cause no trouble).
allprojects {
    val root = findProperty("buildRoot") ?: "${System.getProperty("user.home")}/.tkplay-target/mobile"
    layout.buildDirectory.set(file("$root/$name"))
}
