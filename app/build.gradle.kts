import java.util.Properties

plugins {
    id("com.android.application")
}

// Release signing: keystore.properties + signing/dfumac-release.p12 are NOT in the repository
// anymore (the 1.0.x key was publicly exposed and is rotated in 1.1.0). Local builds bring
// their own keystore.properties; CI materializes them from repository Secrets
// (RELEASE_KEYSTORE_BASE64 / RELEASE_KEYSTORE_PASSWORD / RELEASE_KEY_ALIAS).
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "app.dfumac"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.dfumac"
        minSdk = 30
        targetSdk = 36
        versionCode = 11
        versionName = "1.1.0"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        buildConfig = true   // Core 通过 BuildConfig.VERSION_NAME 把版本号交给 UI
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // 单元测试里没有 Android 的 org.json 实现，换成真实库
    testImplementation("org.json:json:20240303")
}
