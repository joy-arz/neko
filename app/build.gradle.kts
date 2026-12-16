plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
android {
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    namespace = "dev.localreels.app"
    compileSdk = 36
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        applicationId = "dev.localreels.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 114
        versionName = "0.1.14"
    }
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
        }
    }
    val keys = file(System.getenv("NEKO_SIGNING_DIR") ?: "${System.getProperty("user.home")}/.config/neko")
    if (keys.resolve("release.p12").isFile) {
        signingConfigs.create("neko") {
            storeFile = keys.resolve("release.p12")
            storePassword = keys.resolve("password").readText().trim()
            keyAlias = "neko"
            keyPassword = storePassword
        }
    }
    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.findByName("neko")
        }
        create("benchmark") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    packaging { jniLibs.useLegacyPackaging = true }
    buildFeatures { compose = true; buildConfig = true }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("org.aomedia.avif.android:avif:1.3.0.841110fd")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("junit:junit:4.13.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.6.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.6.1")
    implementation("androidx.media3:media3-transformer:1.6.1")
    implementation("androidx.media3:media3-ui:1.6.1")
    implementation(project(":source"))
    implementation(project(":share"))
    implementation("dev.jdtech.mpv:libmpv:1.0.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.2.0")
    implementation("io.coil-kt.coil3:coil-compose:3.2.0")
    implementation("io.coil-kt.coil3:coil-video:3.2.0")
    implementation("io.coil-kt.coil3:coil-gif:3.2.0")
    implementation(project(":media"))
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3:1.3.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
}
