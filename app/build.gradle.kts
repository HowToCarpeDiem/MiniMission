import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

fun loadProps(name: String) = Properties().apply {
    rootProject.file(name).takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

// Klucze DJI czytane z local.properties (poza repo); fallback na -P / ~/.gradle/gradle.properties.
val localProps = loadProps("local.properties")
fun prop(name: String): String? = localProps.getProperty(name) ?: project.findProperty(name) as String?

// Podpis wersji release: keystore.properties (poza repo) z storeFile, storePassword, keyAlias, keyPassword.
val keystoreProps = loadProps("keystore.properties")
val hasReleaseKeystore = listOf("storeFile", "storePassword", "keyAlias", "keyPassword").all { keystoreProps.getProperty(it) != null }

// Osobny klucz DJI dla wersji debug (pakiet com.dronemini3.minimission.debug). Bez niego debug ma ten
// sam pakiet i klucz co release - wtedy obie wersje nie moga byc zainstalowane naraz.
val debugApiKey = prop("DJI_AIRCRAFT_API_KEY_DEBUG")

android {
    namespace = "com.dronemini3.minimission"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.dronemini3.minimission"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        manifestPlaceholders["DJI_API_KEY"] = prop("DJI_AIRCRAFT_API_KEY") ?: ""
        manifestPlaceholders["appLabel"] = "MiniMission"
        // Tylko jezyki aplikacji (angielski domyslny, polski) - bez tlumaczen z bibliotek na inne jezyki.
        resourceConfigurations += listOf("en", "pl")

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        if (hasReleaseKeystore) create("release") {
            storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Bez keystore.properties (np. ktos buduje ze zrodel) - podpis kluczem debug, zeby APK dalo sie zainstalowac.
            signingConfig = signingConfigs.getByName(if (hasReleaseKeystore) "release" else "debug")
        }
        debug {
            isMinifyEnabled = false
            if (debugApiKey != null) {
                applicationIdSuffix = ".debug"
                versionNameSuffix = "-debug"
                manifestPlaceholders["DJI_API_KEY"] = debugApiKey
                manifestPlaceholders["appLabel"] = "MiniMission Debug"
            }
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
