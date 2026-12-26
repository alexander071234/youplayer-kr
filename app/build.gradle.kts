plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.youplayer.kr"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.youplayer.kr"
        minSdk = 26
        targetSdk = 34
        versionCode = 52
        versionName = "1.0.51"

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    buildFeatures {
        buildConfig = true
    }

    flavorDimensions += "device"
    productFlavors {
        create("phone") {
            dimension = "device"
            buildConfigField("boolean", "IS_TABLET_BUILD", "false")
            buildConfigField("boolean", "ENABLE_AUTO_UPDATE", "true")
        }
        create("tablet") {
            dimension = "device"
            applicationIdSuffix = ".tablet"
            resValue("string", "app_name", "YouPlayer Pad")
            buildConfigField("boolean", "IS_TABLET_BUILD", "true")
            buildConfigField("boolean", "ENABLE_AUTO_UPDATE", "false")
        }
    }

    signingConfigs {
        create("fixedSigning") {
            storeFile = file("youplayer-signing.jks")
            storePassword = "youplayer2026"
            keyAlias = "youplayer"
            keyPassword = "youplayer2026"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("fixedSigning")
        }
        debug {
            applicationIdSuffix = ""
            isDebuggable = true
            signingConfig = signingConfigs.getByName("fixedSigning")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.jvmArgs("-Dfile.encoding=UTF-8", "-Dsun.jnu.encoding=UTF-8")
            }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.9.0")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("androidx.media:media:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.3")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.12.2")
    testImplementation("androidx.test:core-ktx:1.6.1")
}
