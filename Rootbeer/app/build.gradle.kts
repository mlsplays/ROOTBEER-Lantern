import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing is optional: local builds without keystore.properties still
// produce the unsigned artifact. The properties file and keystore are local
// secrets and must never be committed.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}
val hasReleaseKeystore = keystorePropsFile.exists()

android {
    namespace = "com.rootbeergroup.rootbeer"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.rootbeergroup.rootbeer"
        minSdk = 30
        targetSdk = 34
        versionCode = 8
        // Display name the user asked for. The release tag stays on the
        // 1.12.2.x lineage (1.12.2.2) so existing installs see the OTA.
        versionName = "1.2.2.2"

        // The GitHub release tag this build was published under. The updater
        // compares against this, not versionName, so the display name and the
        // tag can differ without causing an endless "update available" loop.
        buildConfigField("String", "RELEASE_TAG", "\"1.12.2.2\"")
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Direct ADB client (plain TCP + TLS/wireless debugging) and key/cert generation.
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.bouncycastle:bcprov-jdk15to18:1.81")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.81")
    // libadb exports TLS 1.3 keying material for Wireless Debugging pairing.
    // Without a bundled Conscrypt it reflects into the platform's hidden
    // com.android.org.conscrypt.Conscrypt, which newer Android builds block.
    implementation("org.conscrypt:conscrypt-android:2.10.0")

    // Frida publishes frida-server for Android as .xz archives only. The
    // decompressor runs on the headset, so the latest release can be installed
    // without a PC.
    implementation("org.tukaani:xz:1.10")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
