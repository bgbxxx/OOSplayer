plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.bgbxxx.originplayer"
    compileSdk = 35

    val gitSha = (project.findProperty("gitSha") as? String)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: "local"
    val runNumber = (project.findProperty("runNumber") as? String)
        ?.trim()
        ?.toIntOrNull()
        ?.coerceAtLeast(1)
        ?: 1

    defaultConfig {
        applicationId = "com.bgbxxx.originplayer"
        minSdk = 31
        targetSdk = 35
        versionCode = runNumber
        versionName = "1.0.$gitSha#$runNumber"

        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")
        buildConfigField("String", "GITHUB_REPO", "\"bgbxxx/OOSplayer\"")
    }

    signingConfigs {
        create("release") {
            val ksPath = providers.environmentVariable("RELEASE_KEYSTORE_PATH").orNull?.trim()
            val ksPass = providers.environmentVariable("RELEASE_STORE_PASSWORD").orNull
            val ksAlias = providers.environmentVariable("RELEASE_KEY_ALIAS").orNull
            val ksKeyPass = providers.environmentVariable("RELEASE_KEY_PASSWORD").orNull
            if (!ksPath.isNullOrEmpty() && file(ksPath).exists()) {
                storeFile = file(ksPath)
                storePassword = ksPass
                keyAlias = ksAlias
                keyPassword = ksKeyPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            val releaseSigning = signingConfigs.getByName("release")
            signingConfig = if (releaseSigning.storeFile != null) {
                releaseSigning
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.palette:palette-ktx:1.0.0")
    implementation("androidx.dynamicanimation:dynamicanimation:1.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
}
