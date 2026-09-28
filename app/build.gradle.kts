import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.dronemini3.minimission"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.dronemini3.minimission"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        // Klucz czytany z local.properties (poza repo); fallback na -P / ~/.gradle/gradle.properties.
        val localProps = Properties().apply {
            rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
        }
        manifestPlaceholders["DJI_API_KEY"] = localProps.getProperty("DJI_AIRCRAFT_API_KEY")
            ?: project.findProperty("DJI_AIRCRAFT_API_KEY") as String?
            ?: ""

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        getByName("debug") {
            // domyslny debug keystore Androida - wystarczy do testow na S23
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
        debug {
            isMinifyEnabled = false
        }
    }

    packaging {
        jniLibs {
            pickFirsts += setOf(
                "lib/arm64-v8a/libc++_shared.so"
            )
        }
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt"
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

    buildFeatures {
        viewBinding = true
    }
}

dependencies {
    // DJI Mobile SDK V5 - wersja 5.18.0 (najnowsza stabilna w Maven Central, sprawdzona)
    compileOnly("com.dji:dji-sdk-v5-aircraft-provided:5.18.0")
    implementation("com.dji:dji-sdk-v5-aircraft:5.18.0")
    runtimeOnly("com.dji:dji-sdk-v5-networkImp:5.18.0")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")

    // Mapa: MapLibre (open source, bez klucza API). Kafelki: OpenFreeMap + Esri World Imagery.
    implementation("org.maplibre.gl:android-sdk:13.6.0")

    testImplementation("junit:junit:4.13.2")
    // Prawdziwa implementacja org.json dla testow JVM (w android.jar sa tylko zaslepki).
    testImplementation("org.json:json:20240303")
}
