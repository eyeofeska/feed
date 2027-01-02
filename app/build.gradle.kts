import java.util.Properties

plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.2.21"
}

// The signing key never enters this public repository. Its folder is named by FEED_KEYS on the machine that builds a release.
val keyFolder = System.getenv("FEED_KEYS")?.let(::File)

android {
    namespace = "io.github.eyeofeska.feed"
    compileSdk = 36
    defaultConfig {
        applicationId = "io.github.eyeofeska.feed"
        minSdk = 31
        targetSdk = 36
        versionCode = 6
        versionName = "1.5"
    }
    signingConfigs {
        if (keyFolder != null) create("feed") {
            val p = Properties().apply { File(keyFolder, "keystore.properties").inputStream().use(::load) }
            storeFile = File(keyFolder, "feed.jks")
            storePassword = p.getProperty("storePassword")
            keyAlias = p.getProperty("keyAlias")
            keyPassword = p.getProperty("storePassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("feed") ?: signingConfigs.getByName("debug")   // GitHub tests the app with a key of its own
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
    testOptions { unitTests { isIncludeAndroidResources = true } }
    lint { warningsAsErrors = false }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("org.json:json:20240303")
}
