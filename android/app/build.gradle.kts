import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release signing: put storeFile, storePassword, keyAlias and keyPassword into
// keystore.properties next to settings.gradle.kts (it stays out of git). Without the file
// the release build is left unsigned, so nobody publishes an APK signed with the debug key.
val keystore = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}

android {
    namespace = "com.densky.awgpanel"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.densky.awgpanel"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        if (keystore.isNotEmpty()) {
            create("release") {
                storeFile = keystore["storeFile"]?.let { rootProject.file(it.toString()) }
                storePassword = keystore["storePassword"]?.toString()
                keyAlias = keystore["keyAlias"]?.toString()
                keyPassword = keystore["keyPassword"]?.toString()
            }
        }
    }

    buildTypes {
        // The demo server (docs/android-client.md, section 7) is reached over adb reverse, as 127.0.0.1.
        // A real tunnel's own address goes here too — see "Другой адрес туннеля" in android/README.md.
        debug {
            buildConfigField("String", "DEFAULT_SERVER", "\"http://127.0.0.1:51899/\"")
            buildConfigField("String", "CLEARTEXT_HOSTS", "\"10.8.0.1,127.0.0.1\"")
        }
        release {
            buildConfigField("String", "DEFAULT_SERVER", "\"\"")
            buildConfigField("String", "CLEARTEXT_HOSTS", "\"10.8.0.1\"")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")?.takeIf { it.storeFile != null }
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
        }
    }

    testOptions {
        unitTests {
            // Robolectric runs the Compose UI on the JVM and needs the merged manifest and resources.
            isIncludeAndroidResources = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

tasks.withType<Test>().configureEach {
    // DemoServerTest talks to the demo server of docs/android-client.md (section 7) and is skipped
    // unless Gradle is started with -PdemoServer; LivePanelTest does the same against a live panel
    // over the real tunnel (-PlivePanel, its address passed as -PlivePanelUrl=http://host:port/).
    systemProperty("awg.demo", (project.findProperty("demoServer") != null).toString())
    systemProperty("awg.live", (project.findProperty("livePanel") != null).toString())
    (project.findProperty("livePanelUrl") as String?)?.let { systemProperty("awg.live.url", it) }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(platform(libs.okhttp.bom))
    implementation(libs.okhttp.client)
    implementation(libs.zxing.core)
    implementation(libs.androidx.security.crypto)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.espresso.core)
    testImplementation(libs.robolectric)
}
