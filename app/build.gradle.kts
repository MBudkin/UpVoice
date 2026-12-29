import java.util.Properties

plugins { id("com.android.application") }

// Ключ подписи лежит вне git. Без него обновить уже установленное приложение нельзя.
val signing = Properties().apply {
    rootProject.file("keystore/signing.properties").takeIf { it.exists() }?.inputStream()?.use(::load)
}

android {
    namespace = "app.upvoice"
    compileSdk = 37
    defaultConfig {
        applicationId = "app.upvoice"
        minSdk = 28
        targetSdk = 36
        versionCode = 5
        versionName = "1.2.2"
        // git blob sha1 файла assets/asr.bin: по нему видно, изменилась ли модель в репозитории tinyasr
        buildConfigField("String", "MODEL_SHA", "\"b3c9fc7d8f0270eaeae847dfb85d43e81450308f\"")
    }
    buildFeatures { buildConfig = true }
    signingConfigs {
        if (signing.isNotEmpty()) create("release") {
            storeFile = rootProject.file("keystore/" + signing.getProperty("file"))
            storePassword = signing.getProperty("password")
            keyAlias = signing.getProperty("alias")
            keyPassword = signing.getProperty("password")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release")
            ndk { abiFilters += "arm64-v8a" }
        }
    }
    androidResources { noCompress += "bin" }
    lint { disable += "OldTargetApi" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
}
