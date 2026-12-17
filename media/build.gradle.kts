plugins {
    id("com.android.library")
    id("com.google.devtools.ksp")
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
android {
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    namespace = "dev.localreels.media"
    compileSdk = 37
    defaultConfig { minSdk = 26 }
}
ksp { arg("room.schemaLocation", file("schemas").absolutePath) }
dependencies {
    implementation("androidx.room:room-runtime:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")
}
