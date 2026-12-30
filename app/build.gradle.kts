plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.zairxon.uzkeyboard"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.zairxon.uzkeyboard"
        minSdk = 24
        targetSdk = 34
        versionCode = 29
        versionName = "2.18"
    }

    // Ключ подписи в репозитории не хранится (репозиторий публичный). CI берёт его из
    // секретов KS_B64/KS_PASS; локальная копия — D:\\Keystores\\zairkey.
    // Без переменных окружения debug подписывается обычным debug-ключом, release — никаким.
    val ksFile = System.getenv("ZAIRKEY_KEYSTORE")
    if (ksFile != null) {
        signingConfigs {
            create("stable") {
                storeFile = file(ksFile)
                storePassword = System.getenv("ZAIRKEY_PASS")
                keyAlias = "zairkey"
                keyPassword = System.getenv("ZAIRKEY_PASS")
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.findByName("stable") ?: signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("stable")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
}
