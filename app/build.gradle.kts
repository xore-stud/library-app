import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Только внешний приватный файл; секреты не хранятся в исходниках или APK.
val signingPropertiesPath = providers.environmentVariable("LIBRARY_SIGNING_PROPERTIES").orNull
val releaseSigningProperties = Properties().apply {
    if (signingPropertiesPath != null) {
        file(signingPropertiesPath).inputStream().use { load(it) }
    }
}

android {
    namespace = "org.lecturelibrary.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.lecturelibrary.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 6
        versionName = "0.1.4.1"
        // Публичные адреса xore-stud. Токены и ключи приложению не нужны.
        buildConfigField("String", "CATALOG_VERSION_URL", "\"https://xore-stud.github.io/library-registry/version.json\"")
        buildConfigField("String", "UPDATE_MANIFEST_URL", "\"https://raw.githubusercontent.com/xore-stud/library-updates/main/updates/stable.json\"")
        buildConfigField("String", "UPDATE_REPOSITORY", "\"xore-stud/library-updates\"")
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    signingConfigs {
        if (signingPropertiesPath != null) {
            create("production") {
                storeFile = file(requireNotNull(releaseSigningProperties.getProperty("storeFile")))
                storePassword = requireNotNull(releaseSigningProperties.getProperty("storePassword"))
                keyAlias = requireNotNull(releaseSigningProperties.getProperty("keyAlias"))
                keyPassword = requireNotNull(releaseSigningProperties.getProperty("keyPassword"))
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            isDebuggable = false
            if (signingPropertiesPath != null) signingConfig = signingConfigs.getByName("production")
        }
    }
    testOptions { unitTests.isReturnDefaultValues = false }
    lint { abortOnError = true }
}

tasks.matching { it.name == "packageRelease" }.configureEach {
    doFirst {
        check(signingPropertiesPath != null) {
            "Для release задайте LIBRARY_SIGNING_PROPERTIES — путь к приватному файлу подписи вне репозитория"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    testImplementation("junit:junit:4.13.2")
}
