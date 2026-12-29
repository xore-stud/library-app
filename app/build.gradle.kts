plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "org.lecturelibrary.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.lecturelibrary.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "0.1.2"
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
    buildTypes {
        release {
            isMinifyEnabled = false
            // Ключ выпуска добавляется владельцем позже, в Git его не помещать.
        }
    }
    testOptions { unitTests.isReturnDefaultValues = false }
    lint { abortOnError = true }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    testImplementation("junit:junit:4.13.2")
}
