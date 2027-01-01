plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val signingEnv = listOf("KEYSTORE_PATH", "KEYSTORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD")
    .associateWith { providers.environmentVariable(it).orNull }
val useReleaseKey = !signingEnv["KEYSTORE_PATH"].isNullOrBlank()
require(signingEnv.values.all { it.isNullOrBlank() } || signingEnv.values.all { !it.isNullOrBlank() }) {
    "正式签名需同时配置 KEYSTORE_PATH、KEYSTORE_PASSWORD、KEY_ALIAS 和 KEY_PASSWORD"
}
if (useReleaseKey) {
    require(file(signingEnv.getValue("KEYSTORE_PATH")!!).isFile) { "找不到指定的正式签名文件" }
}

android {
    namespace = "io.github.soramaru.gitdock"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.soramaru.gitdock"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "0.3.1"
    }

    signingConfigs {
        if (useReleaseKey) {
            create("release") {
                storeFile = file(signingEnv.getValue("KEYSTORE_PATH")!!)
                storePassword = signingEnv.getValue("KEYSTORE_PASSWORD")
                keyAlias = signingEnv.getValue("KEY_ALIAS")
                keyPassword = signingEnv.getValue("KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (useReleaseKey) "release" else "debug")
            buildConfigField("boolean", "TEMPORARY_SIGNING", (!useReleaseKey).toString())
        }
        debug {
            buildConfigField("boolean", "TEMPORARY_SIGNING", "true")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        aidl = true
        compose = true
        buildConfig = true
    }
    lint {
        abortOnError = true
        checkReleaseBuilds = false
        disable += setOf("QueryAllPackagesPermission", "RequestInstallPackagesPolicy", "GradleDependency", "AndroidGradlePluginVersion")
    }
    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
}

kotlin {
    jvmToolchain(17)
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(libs.androidx.core)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.compose)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.graphics)
    implementation(libs.compose.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.androidx.datastore)
    implementation(libs.androidx.work)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.okhttp.client)
    implementation(libs.jsoup)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.android)
    implementation(libs.coil.compose)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
