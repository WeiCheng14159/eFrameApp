plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release signing: Gradle properties locally (~/.gradle/gradle.properties) or environment
// variables in CI. See README "Release signing".
fun signingValue(property: String, env: String): String? =
    providers.gradleProperty(property).orElse(providers.environmentVariable(env)).orNull?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingValue("einkReleaseStoreFile", "EINK_RELEASE_STORE_FILE")

android {
    namespace = "io.github.weicheng14159.einknfc"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "io.github.weicheng14159.einknfc"
        minSdk = 29
        targetSdk = 36
        // CI passes these from the git tag; local builds default to 1 / "1.0".
        versionCode = providers.gradleProperty("appVersionCode").orNull?.toInt() ?: 1
        versionName = providers.gradleProperty("appVersionName").orNull ?: "1.0"
    }

    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = signingValue("einkReleaseStorePassword", "EINK_RELEASE_STORE_PASSWORD")
                keyAlias = signingValue("einkReleaseKeyAlias", "EINK_RELEASE_KEY_ALIAS")
                keyPassword = signingValue("einkReleaseKeyPassword", "EINK_RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Without a keystore the release APK is built unsigned (and cannot be installed).
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            // Render tests save sample e-ink pages to app/build/previews/ for a visual check.
            test.systemProperty("previews.dir", layout.buildDirectory.dir("previews").get().asFile.path)
        }
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.tooling.preview)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    implementation(libs.work.runtime)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}
