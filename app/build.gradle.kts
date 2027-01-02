import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// رقم النسخة: يتغير مع كل تحديث
val versionNo = 40
// فلاج البناء: abi32 = نسخة 32-بت (الأصل 64-بت)
val abi32 = (project.findProperty("abi32") as String?) == "true"
val buildDate: String = ZonedDateTime.now(ZoneId.of("Africa/Cairo"))
    .format(DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm"))

android {
    namespace = "com.gipril.scanner"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.gipril.scanner"
        minSdk = 24
        targetSdk = 34
        // رقم البناء الرسمي ما ينزلش تحت 90 عشان يتركب فوق أي تجريبية (الرسمية 20 كانت 40، وتجريبية 21 = 41، و22 = 42، و23 = 43، و24 و25 رسمي = 50، وتجريبية 26 = 60، ورسمي 26 = 70، ورسمي 36 = 80، وتجريبية 37 = 81)
        versionCode = (project.findProperty("vc") as String?)?.toInt()
            ?: maxOf(100, (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt())
        versionName = "$versionNo"
        buildConfigField("int", "VERSION_NO", "$versionNo")
        buildConfigField("String", "BUILD_DATE", "\"$buildDate\"")
        // نسخة 64-بت لوحدها بتصغّر الملف من ~35 ميجا لحوالي 18
        ndk { abiFilters += if (abi32) listOf("armeabi-v7a") else listOf("arm64-v8a") }
    }

    signingConfigs {
        create("rel") {
            storeFile = file("release.jks")
            storePassword = "scanner123"
            keyAlias = "scanner"
            keyPassword = "scanner123"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("rel")
        }
        debug { signingConfig = signingConfigs.getByName("rel") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    androidResources { noCompress += "onnx" }
    packaging { jniLibs { useLegacyPackaging = true } }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    val camerax = "1.3.4"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("org.opencv:opencv:4.10.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.18.0")
}
