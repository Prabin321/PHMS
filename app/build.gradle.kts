plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.phms.app"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.phms.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Manual checks run only through `adb shell am instrument`; see docs/engineering.md.
        // v8 -> v9 upgrade fixtures (-e phmsUpgradeFixture):
        testInstrumentationRunnerArguments["notPackage"] = "com.phms.app.upgrade"
        // Layout screenshots (-e phmsLayoutCheck), marked @ManualOnly:
        testInstrumentationRunnerArguments["notAnnotation"] = "com.phms.app.manual.ManualOnly"
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // Exported Room schemas are packaged as androidTest assets and read by the ExportedSchema test helper
    // (androidTest data/ExportedSchema.kt) to build historical databases for migration tests.
    sourceSets {
        getByName("androidTest") {
            assets.directories.add("$projectDir/schemas")
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation("androidx.compose.material:material-icons-core")
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.libphonenumber)
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
    // Room database
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Room database tests
    androidTestImplementation(libs.androidx.room.testing)

    // Monitoring Phase 2C: background owner-notification delivery (approved for this phase)
    implementation(libs.androidx.work.runtime.ktx)
    androidTestImplementation(libs.androidx.work.testing)

}
