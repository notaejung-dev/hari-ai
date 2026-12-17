// 앱 모듈 빌드 설정: SDK 버전과 라이브러리 의존성
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.haribot"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.haribot"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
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
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }
}

dependencies {
    implementation("androidx.compose.ui:ui:1.6.8")
    implementation("androidx.compose.material3:material3:1.2.1")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.core:core-ktx:1.13.1")

    // 카메라와 얼굴 감지
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("com.google.mlkit:face-detection:16.1.6")

    // 제미나이 API 호출과 JSON 처리
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // 구글 계정 권한 요청용 라이브러리
    implementation("com.google.android.gms:play-services-auth:21.2.0")
    implementation("org.json:json:20240303")
}
