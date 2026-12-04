plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.aldlelah.flightsim"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.aldlelah.flightsim"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        viewBinding = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)

    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.0")

    // MapLibre Native — renders the satellite + vector street/building layers
    // and drives the flight camera (center/zoom/bearing/tilt).
    implementation("org.maplibre.gl:android-sdk:13.6.1")

    // Nominatim (OSM) search requests.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // بوابة الاشتراك (منسوخة 1:1 من app/build.gradle.kts في الدليلة +): مكتبة فوترة
    // Google Play الرسمية + واجهة Play Integrity لفحص صحة التثبيت.
    implementation("com.android.billingclient:billing:7.1.1")
    implementation("com.google.android.play:integrity:1.4.0")
}
