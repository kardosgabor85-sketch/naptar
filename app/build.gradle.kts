plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "hu.kardos.naptar"
    compileSdk = 34

    defaultConfig {
        applicationId = "hu.kardos.naptar"
        minSdk = 26
        // 32: így engedi az Android 13+ a Bluetooth csendes ki/bekapcsolását (Play Áruházon kívüli app)
        targetSdk = 32
        // GitHub Actions futásszám -> minden build frissítésként telepíthető
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }

    signingConfigs {
        create("release") {
            storeFile = file("release.jks")
            storePassword = "naptar123"
            keyAlias = "naptar"
            keyPassword = "naptar123"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}
