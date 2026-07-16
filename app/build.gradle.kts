plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)      // Kotlin 2.0+ Compose compiler plugin (replaces composeOptions block)
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.ksp)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.sonarqube)
    id("jacoco")
}

android {
    namespace  = "com.rajamohan.fluxshare"
    compileSdk = 36  // Fixed: was 34, but targetSdk = 36 — compileSdk must be >= targetSdk

    defaultConfig {
        applicationId = "com.rajamohan.fluxshare"
        minSdk        = 29
        targetSdk     = 36

        // versionCode/versionName are overridable from CI via -PversionCode / -PversionName.
        // CD builds receive an auto-incrementing run number (versionCode) and a semver tag
        // or pre-release slug (versionName) without editing this file.
        // Local / manual builds fall back to the static defaults below.
        versionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
        versionName = project.findProperty("versionName") as String? ?: "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    // Release signing is driven entirely from CI environment variables injected by the CD workflow.
    // If KEYSTORE_PATH is absent (local machine without secrets), the storeFile block is skipped
    // and a local `assembleRelease` / `bundleRelease` will fail at signing validation — intentionally,
    // so unsigned artifacts are never silently produced.
    signingConfigs {
        create("release") {
            val ksPath = System.getenv("KEYSTORE_PATH")
            if (!ksPath.isNullOrBlank()) {
                storeFile     = file(ksPath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias      = System.getenv("KEY_ALIAS")
                keyPassword   = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            // Enables JaCoCo instrumentation for unit tests so coverage data is collected.
            enableUnitTestCoverage = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }

    buildFeatures {
        compose     = true
        buildConfig = true
    }
    // NOTE: composeOptions { kotlinCompilerExtensionVersion } is intentionally absent.
    // The `kotlin-compose` plugin (Kotlin 2.0+) manages the Compose compiler automatically.

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true  // Required for Robolectric-style resource access
            isReturnDefaultValues     = true  // Prevents unmocked Android API calls from throwing
        }
    }
}

dependencies {
    // Core Android
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    // Jetpack Compose
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    // Navigation
    implementation(libs.androidx.navigation.compose)

    // Room
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    // Coroutines
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.core)

    // Kotlinx Serialization
    implementation(libs.kotlinx.serialization.json)

    // DataStore
    implementation(libs.androidx.datastore.preferences)

    // WorkManager
    implementation(libs.androidx.work.runtime.ktx)

    // Accompanist
    implementation(libs.accompanist.permissions)

    // Timber
    implementation(libs.timber)

    // Testing
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}

// ─── JaCoCo ──────────────────────────────────────────────────────────────────
jacoco {
    toolVersion = "0.8.12"
}

tasks.register<JacocoReport>("jacocoTestReport") {
    dependsOn("testDebugUnitTest")
    group       = "Reporting"
    description = "Generate JaCoCo XML + HTML coverage report for the debug unit-test build."

    // Gradle 8 strict task dependency validation: declare explicit ordering for any
    // task that shares the build directory as an output root.
    mustRunAfter("compressDebugAssets", "extractProguardFiles")

    reports {
        xml.required.set(true)   // Consumed by SonarCloud
        html.required.set(true)  // Human-readable; uploaded as CI artifact
    }

    // Exclude generated / DI / Compose boilerplate from coverage metrics.
    val fileFilter = listOf(
        "**/R.class", "**/R\$*.class", "**/BuildConfig.*", "**/Manifest*.*",
        "**/*Test*.*", "android/**/*.*",
        "**/*_Hilt*.*", "**/Hilt_*.*",
        "**/*_Factory.*", "**/*_MembersInjector.*", "**/dagger/**",
        "**/*ComposableSingletons*.*", "**/di/**"
    )

    val debugTree = fileTree("${layout.buildDirectory.get()}/tmp/kotlin-classes/debug") {
        exclude(fileFilter)
    }

    sourceDirectories.setFrom(files("${projectDir}/src/main/java"))
    classDirectories.setFrom(files(debugTree))

    // AGP 8.x with enableUnitTestCoverage = true writes the exec file to:
    //   outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec
    // Using a narrow fileTree (not the whole build dir) avoids Gradle 8 implicit
    // dependency validation errors on compressDebugAssets / extractProguardFiles.
    executionData.setFrom(
        fileTree("${layout.buildDirectory.get()}/outputs/unit_test_code_coverage/debugUnitTest") {
            include("**/*.exec")
        }
    )

}

// ─── SonarCloud ───────────────────────────────────────────────────────────────
// The sonarqube plugin is applied here (not in the root build file with apply false)
// so this extension block is in scope.
//
// ⚠️  Before first CI run, verify sonar.organization and sonar.projectKey match
//    the slugs shown in SonarCloud after project import (see SETUP_GUIDE.md §4).
sonarqube {
    properties {
        property("sonar.host.url",      "https://sonarcloud.io")
        property("sonar.organization",  "rajamohan006")           // ← confirm after import
        property("sonar.projectKey",    "Rajamohan006_FluxShare") // ← confirm after import
        property("sonar.projectName",   "FluxShare")
        property("sonar.sources",       "src/main/java")
        property("sonar.tests",         "src/test/java")
        property(
            "sonar.coverage.jacoco.xmlReportPaths",
            "${layout.buildDirectory.get()}/reports/jacoco/jacocoTestReport/jacocoTestReport.xml"
        )
        property(
            "sonar.android.lint.report",
            "${layout.buildDirectory.get()}/reports/lint-results-debug.xml"
        )
        property("sonar.qualitygate.wait", "true")
    }
}