plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.example.automediaplayer"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.automediaplayer"
        minSdk = 31
        targetSdk = 31
        versionCode = 31
        versionName = "1.0.2"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.ktx)
    // 副驾挂件 WebView 容器本地加载（WebViewAssetLoader），运行时不联网
    implementation(libs.androidx.webkit)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
}