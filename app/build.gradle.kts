import java.util.Properties

plugins {
    id("com.android.application")
}

// Signing secrets live OUTSIDE the source tree. Point at them with
// -PvexKeystoreProps=/path/keystore.properties or VEX_KEYSTORE_PROPS.
val keyPropsPath: String? = (findProperty("vexKeystoreProps") as String?)
    ?: System.getenv("VEX_KEYSTORE_PROPS")
val keyProps = Properties().apply {
    keyPropsPath?.let { p -> file(p).takeIf { it.exists() }?.inputStream()?.use { load(it) } }
}

android {
    namespace = "app.vex.pet"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.vex.pet"
        minSdk = 31
        targetSdk = 36
        versionCode = 2
        versionName = "1.1.0"
    }

    signingConfigs {
        if (keyProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = file(keyProps.getProperty("storeFile"))
                storePassword = keyProps.getProperty("storePassword")
                keyAlias = keyProps.getProperty("keyAlias")
                keyPassword = keyProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions { unitTests.isReturnDefaultValues = true }
    lint {
        abortOnError = true
        checkReleaseBuilds = true
        warningsAsErrors = false
    }
}

dependencies {
    implementation("com.google.mlkit:genai-prompt:1.0.0-beta5")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260814")
}
