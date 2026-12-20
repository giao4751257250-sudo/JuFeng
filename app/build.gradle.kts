plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}
android {
    namespace = "com.localalbum"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.localalbum"
        minSdk = 33
        targetSdk = 35
        versionCode = 4
        versionName = "1.2.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // 一加 Ace5 为 ARM64；只打包目标架构，避免把模拟器/旧 ARM 库装进手机 APK。
        ndk { abiFilters += "arm64-v8a" }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    if (providers.gradleProperty("verifyPhone").orNull == "true") testBuildType = "phoneCheck"
    buildTypes {
        release {
            // 公开版单独签名和安装，避免覆盖验收版及其隔离记录。
            applicationIdSuffix = ".jufeng"
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // 沿用原安装证书以便直接升级。关闭调试，且不带 Compose 调试工具和测试 Activity。
        // 公开分发时使用自己的专用 release 密钥，不要发布本机的签名文件。
        create("acceptance") {
            initWith(getByName("release"))
            applicationIdSuffix = ""
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
        // USB 合成图验收使用独立应用 ID、独立数据库，专用清单移除相册读取权限。
        create("phoneCheck") {
            initWith(getByName("acceptance"))
            applicationIdSuffix = ".phonecheck"
            // 配套 instrumentation 需要在单独的进程包中调用测试接口。
            isMinifyEnabled = false
            isShrinkResources = false
            matchingFallbacks += "release"
        }
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    testOptions { unitTests.isReturnDefaultValues = true }
    sourceSets.maybeCreate("androidTestDebug").assets.srcDir("schemas") // 升级测试只在模拟器运行。
}
ksp { arg("room.schemaLocation", "$projectDir/schemas") }
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.room:room-runtime:2.7.1")
    implementation("androidx.room:room-ktx:2.7.1")
    ksp("androidx.room:room-compiler:2.7.1")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    implementation("io.coil-kt:coil-compose:2.7.0")
    // bundled 模型：第一次启动即可断网识别，不使用 Play Services 下载模型。
    implementation("com.google.mlkit:image-labeling:17.0.9")
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    if (providers.gradleProperty("verifyPhone").orNull == "true") {
        // API 37 移除了旧测试框架调用的 InputManager.getInstance。只升级手机验收 APK。
        androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
        androidTestImplementation("androidx.test.ext:junit:1.3.0")
        androidTestImplementation("androidx.test:rules:1.7.0")
        androidTestImplementation("androidx.test:runner:1.7.0")
    }
    add("androidTestDebugImplementation", "androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.04.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
