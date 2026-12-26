import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// The signing key is kept outside the project; without the same key an update can't be installed over the old version.
val keystore = Properties().apply {
    val f = file("${System.getProperty("user.home")}/.tkplay-keys/android.properties")
    if (f.exists()) f.inputStream().use(::load)
}

android {
    namespace = "com.tkplay.mobile"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.tkplay.mobile"
        minSdk = 29
        targetSdk = 36
        versionCode = 10820
        versionName = "1.8.20"
    }

    signingConfigs {
        if (keystore.isNotEmpty()) create("release") {
            storeFile = file(keystore.getProperty("storeFile"))
            storePassword = keystore.getProperty("password")
            keyAlias = keystore.getProperty("alias")
            keyPassword = keystore.getProperty("password")
        }
    }

    testBuildType = "release"

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    // yt-dlp and FFmpeg must be unpacked as executable files.
    packaging {
        jniLibs.useLegacyPackaging = true
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1,DEPENDENCIES,LICENSE*,NOTICE*}", "META-INF/versions/9/OSGI-INF/**", "org/bouncycastle/pqc/**")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests {
        // Tests with resources need a build folder on the same drive as the project: -PbuildRoot=D:/…
        isIncludeAndroidResources = project.hasProperty("buildRoot")
        all { t ->
            t.maxHeapSize = "1200m"
            // On Turkish Windows "WINDOWS" becomes "wındows" and the test library can't find its own file.
            t.jvmArgs("-Duser.language=en", "-Duser.country=US")
            t.testLogging.showStandardStreams = true
            // Screenshots and the test with a real PC run only when asked for.
            listOf("tkplay.shots", "tkplay.lang", "tkplay.pc", "tkplay.password", "tkplay.ffmpeg", "tkplay.live", "tkplay.list").forEach { k -> System.getProperty(k)?.let { t.systemProperty(k, it) } }
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    val media3 = "1.8.0"
    val ytdl = "0.18.1"
    implementation(platform("androidx.compose:compose-bom:2025.11.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("io.github.junkfood02.youtubedl-android:library:$ytdl")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:$ytdl")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("io.coil-kt.coil3:coil-compose:3.3.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.3.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.82")
    implementation("androidx.webkit:webkit:1.14.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.media3:media3-test-utils-robolectric:$media3")
}
