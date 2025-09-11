plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("maven-publish")
}

android {
    namespace = "com.parithidb.videosummarizer"
    compileSdk = 34

    defaultConfig {
        minSdk = 21
        targetSdk = 34

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")

        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions {
        jvmTarget = "1.8"
    }
}

publishing {
    publications {
        create<MavenPublication>("release") {
            afterEvaluate {
                from(components["release"])
            }
            groupId = "com.github.ParithiAndroid"
            artifactId = "VideoSummarizer"
            version = "1.0.0"
        }
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)


    // Exoplayer
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")

    // FFmpegKit (hosted on MavenCentral/JitPack)
//    implementation("com.arthenica:ffmpeg-kit-full:4.5.LTS")
//     or fallback:
//    implementation("com.github.tanersener:ffmpeg-kit:4.4.LTS")

    // Vosk (alphacephei repo)
    // Vosk (exclude bundled JNA)
//    implementation("com.alphacephei:vosk-android:0.3.46") {
//        exclude(group = "net.java.dev.jna", module = "jna")
//    }
////    implementation("net.java.dev.jna:jna:5.12.1")
//
//    // JNA with Android native libs (.so files)
//    implementation("net.java.dev.jna:jna:5.17.0")

    // Coroutines + ONNX
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.19.0")

}