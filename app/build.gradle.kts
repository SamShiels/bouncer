plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.sam.bouncer"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sam.bouncer"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
    lintOptions {
        // The lint worker only reads the legacy lintOptions surface in AGP
        // 8.7.3 (the new `lint { }` DSL is silently ignored — verified).
        //
        // The androidx.lifecycle 2.9.0 lint bundle's
        // NonNullableMutableLiveDataDetector UAST detector crashes with the
        // Kotlin 2.0.21 analysis API ("Found class KaCallableMemberCall,
        // but interface was expected"), failing every lint run. In this
        // AGP version only a per-issue severity override in the config file
        // stops it (both `disable("...")` here and the config's <disable>
        // element are ignored for bundled checks). Remove when on an AGP
        // with the fix.
        lintConfig = file("lint.xml")
    }
    testOptions {
        // Unit tests exercise code that may touch android.util.Log (the
        // preload failure path); without this, every stub call throws.
        unitTests.isReturnDefaultValues = true
    }
}
kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
        freeCompilerArgs.add("-opt-in=kotlin.ExperimentalStdlibApi")
    }
}

dependencies {
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.activity.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.navigation.compose)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.work.runtime.ktx)
    implementation(libs.okhttp)
    implementation(libs.moshi)
    implementation(libs.moshi.kotlin)
    implementation(libs.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    debugImplementation(libs.compose.ui.tooling)
}
