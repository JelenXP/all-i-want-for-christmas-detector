import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Podpis vydání: keystore.properties (není v gitu) s storeFile, storePassword, keyAlias, keyPassword.
// Bez něj se release podepíše ladicím klíčem.
val signing = rootProject.file("keystore.properties").takeIf { it.exists() }
    ?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }

android {
    namespace = "eu.deersolutions.songdetector"
    compileSdk = 36

    defaultConfig {
        applicationId = "eu.deersolutions.songdetector"
        minSdk = 29
        targetSdk = 36
        versionCode = 2
        versionName = "1.0.0"
        // repozitář, kde aplikace hledá nové verze (GitHub Releases)
        buildConfigField("String", "UPDATE_REPO", "\"JelenXP/all-i-want-for-christmas-detector\"")
    }

    buildFeatures { buildConfig = true }

    signingConfigs {
        if (signing != null) create("release") {
            storeFile = file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (signing != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    testImplementation("junit:junit:4.13.2")
}

// tools/make-reference.ps1 předá cestu k WAV souboru; test MakeReference z něj vytvoří assets/reference.bin
tasks.withType<Test>().configureEach {
    for (p in listOf("refInput", "evalSong", "evalBells", "evalVariants", "evalDiagVariant", "evalSpeeds", "evalTestSpeeds", "refSpeeds", "evalNeg", "evalChromaWindow"))
        providers.gradleProperty(p).orNull?.let { systemProperty(p, it) }
    maxHeapSize = "2g"
    systemProperty("refOutput", file("src/main/assets/reference.bin").absolutePath)
    outputs.upToDateWhen { false }
    testLogging { showStandardStreams = true }
}
