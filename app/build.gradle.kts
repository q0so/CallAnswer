import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.autoanswer.recorder"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.autoanswer.recorder"
        minSdk = 31
        targetSdk = 36
        versionCode = 3
        versionName = "3.0"
    }
    lint {
        disable += "BlockedPrivateApi"
        checkReleaseBuilds = false   // a lint finding must never stop the release build
        abortOnError = false
    }
    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Fixed keystore: every build is signed with the same key, so a new APK installs over the previous one
    // and Android accepts it (an unsigned release APK cannot be installed at all).
    signingConfigs {
        create("release") {
            storeFile = file("release.jks")
            storePassword = "callanswer"
            keyAlias = "callanswer"
            keyPassword = "callanswer"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")

    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:4.3")
}
