plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.imagegen.frpclient"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.imagegen.frpclient"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"

        ndk {
            // 交叉编译只产出 arm64；需要 32 位再补 armeabi-v7a
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildFeatures {
        viewBinding = true
    }

    // 原生客户端要作为可执行文件被拉起，必须解压到 nativeLibraryDir
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    signingConfigs {
        getByName("debug") {
            // 沙箱里 ~/.android 只读，用仓库内的 debug keystore
            storeFile = file("../debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    lint {
        abortOnError = false
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

// Robolectric 会把下载锁和 android-all 放到 user.home，沙箱里那里只读
tasks.withType<Test>().configureEach {
    val home = rootProject.file(".robolectric-home")
    home.mkdirs()
    systemProperty("user.home", home.absolutePath)
    // 走离线模式：android-all 用镜像预下载到 deps/，避免测试时联网
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", File(home, "deps").apply { mkdirs() }.absolutePath)
}
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.12.2")
}
