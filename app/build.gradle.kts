plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.theprobyte.notes"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.theprobyte.notes"
        minSdk = 33
        targetSdk = 35
        versionCode = buildNumber
        versionName = "0.1.$buildNumber"
    }

    // Gradle never sees the signing key: CI builds this unsigned, then signs it in a separate job
    // with the key from repo secrets (see .github/workflows/build.yml).

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    // Nothing but Android itself. Plain JVM tests only: Android's own org.json is a stub off the phone.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
