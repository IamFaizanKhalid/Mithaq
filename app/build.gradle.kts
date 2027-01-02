import java.io.File
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val hasReleaseKeystore = keystorePropertiesFile.isFile
val normalizedKeystoreProperties = Properties().apply {
    if (hasReleaseKeystore) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}.entries.associate { (key, value) ->
    key.toString().lowercase().replace(Regex("[^a-z0-9]"), "") to value.toString().trim()
}

fun keystoreProperty(vararg names: String): String? =
    names.firstNotNullOfOrNull { name -> normalizedKeystoreProperties[name]?.takeIf { it.isNotBlank() } }

fun resolveKeystorePath(raw: String): File {
    val direct = File(raw)
    if (direct.isAbsolute) return direct
    val fromRoot = File(rootProject.projectDir, raw)
    if (fromRoot.exists()) return fromRoot
    val fromModule = File(project.projectDir, raw)
    if (fromModule.exists()) return fromModule
    return fromRoot
}

android {
    namespace = "com.iamfaizankhalid.mithaq"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.iamfaizankhalid.mithaq"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "1.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    splits {
        abi {
            isEnable = providers.gradleProperty("abiSplits")
                .map { it.toBoolean() }
                .getOrElse(false)
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                val storeFileValue = keystoreProperty(
                    "storefile",
                    "keystorefile",
                    "keystore",
                    "store",
                )
                val storePasswordValue = keystoreProperty(
                    "storepassword",
                    "keystorepassword",
                )
                val keyAliasValue = keystoreProperty("keyalias", "alias")
                val keyPasswordValue = keystoreProperty(
                    "keypassword",
                    "keyaliaspassword",
                    "aliaspassword",
                    "keypass",
                    "password",
                ) ?: storePasswordValue
                require(!storeFileValue.isNullOrBlank()) {
                    "keystore.properties: storeFile is missing"
                }
                require(!storePasswordValue.isNullOrBlank()) {
                    "keystore.properties: storePassword is missing"
                }
                require(!keyAliasValue.isNullOrBlank()) {
                    "keystore.properties: keyAlias is missing"
                }
                require(!keyPasswordValue.isNullOrBlank()) {
                    "keystore.properties: keyPassword is missing"
                }
                storeFile = resolveKeystorePath(storeFileValue)
                storePassword = storePasswordValue
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        debug {
            // Allows local debug builds to sit beside the release app and
            // keeps their identities, service addresses and data separate.
            applicationIdSuffix = ".debug"
        }
        release {
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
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
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":sdk"))

    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.zxing.core)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
