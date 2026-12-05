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
        versionCode = 6
        versionName = "1.4.0"
    }

    buildFeatures { buildConfig = true }

    // Two builds from one source tree:
    //  play = full feature set (Gemini Nano via ML Kit, Google Play Billing; billing stays OFF until the Play Console exists)
    //  foss = F-Droid build: no Google/proprietary libraries at all, rule-based offline brain by default.
    flavorDimensions += "dist"
    productFlavors {
        create("play") {
            dimension = "dist"
            // off  = monetisation disabled, everything unlocked (default until the Play Console org account exists)
            // demo = local pretend purchases for testing the screens; never talks to Google, never charges
            // live = real Google Play Billing (needs the Console products set up first)
            buildConfigField("String", "BILLING_MODE", "\"${(findProperty("vexBilling") as String?) ?: "off"}\"")
        }
        create("foss") {
            dimension = "dist"
            // Separate app id: F-Droid signs with its own key, so it can never update over a Play/sideloaded install.
            applicationIdSuffix = ".foss"
            versionNameSuffix = "-foss"
            buildConfigField("String", "BILLING_MODE", "\"none\"")
        }
    }

    // Reproducible-build friendly: no encrypted Google dependency blob, no VCS info file, stable output.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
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
            vcsInfo.include = false
        }
        // Side-by-side test APK: sits next to the release app.vex.pet (different id, debug-signed).
        // Do not use the release keystore. No FileProvider / custom permission to suffix; Keystore aliases are per-app.
        create("laptoptest") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".laptoptest"
            versionNameSuffix = "-laptoptest"
            isDebuggable = true
            matchingFallbacks += "debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging { resources.excludes += setOf("META-INF/version-control-info.textproto", "META-INF/*.version") }

    testOptions { unitTests.isReturnDefaultValues = true }
    lint {
        abortOnError = true
        checkReleaseBuilds = true
        warningsAsErrors = false
    }
}

dependencies {
    // play flavor only (proprietary). Keep each on its own "playImplementation" line: the F-Droid recipe strips them with sed.
    "playImplementation"("com.google.mlkit:genai-prompt:1.0.0-beta5")
    "playImplementation"("com.android.billingclient:billing-ktx:9.1.0")
    // everything below is free software (Apache-2.0)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260814")
}
