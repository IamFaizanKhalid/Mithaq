import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.gradle.api.publish.maven.MavenPublication

plugins {
    alias(libs.plugins.android.library)
    id("com.gradleup.nmcp")
    `maven-publish`
    signing
}

android {
    namespace = "com.iamfaizankhalid.mithaq.sdk"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
        buildConfigField("String", "SERVICE_PACKAGE", "\"com.iamfaizankhalid.mithaq\"")
        buildConfigField("String", "SERVICE_ACTION", "\"com.iamfaizankhalid.mithaq.SERVICE\"")
        buildConfigField(
            "String",
            "PERMISSION",
            "\"com.iamfaizankhalid.mithaq.permission.ACCESS_SERVICE\"",
        )
    }

    buildTypes {
        debug {
            buildConfigField("String", "SERVICE_PACKAGE", "\"com.iamfaizankhalid.mithaq.debug\"")
            buildConfigField("String", "SERVICE_ACTION", "\"com.iamfaizankhalid.mithaq.debug.SERVICE\"")
            buildConfigField(
                "String",
                "PERMISSION",
                "\"com.iamfaizankhalid.mithaq.debug.permission.ACCESS_SERVICE\"",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        aidl = true
        buildConfig = true
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

val sdkVersion: String = providers.gradleProperty("mithaqSdkVersion").get()

// AIDL emits a zero-byte placeholder for parcelable MithaqResult next to the
// real source file, so the sources jar must not treat that duplicate path as
// an error. Keep the first (real) source and skip the placeholder. AGP sets
// FAIL while creating the task, so configure it after all projects evaluate.
gradle.projectsEvaluated {
    tasks.named<Jar>("sourceReleaseJar") {
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    }
}

val javadocJar = tasks.register<Jar>("javadocJar") {
    archiveBaseName.set("sdk")
    archiveVersion.set(sdkVersion)
    archiveClassifier.set("javadoc")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation(libs.junit)
}

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"])
                groupId = "io.github.iamfaizankhalid.mithaq"
                artifactId = "sdk"
                version = sdkVersion
                artifact(javadocJar)
                pom {
                    name.set("Mithaq SDK")
                    description.set("Application-facing IPC contract for the Mithaq connectivity platform.")
                    url.set("https://github.com/iamfaizankhalid/Mithaq")
                    licenses {
                        license {
                            name.set("Apache License, Version 2.0")
                            url.set("https://www.apache.org/licenses/LICENSE-2.0")
                        }
                    }
                    developers {
                        developer {
                            id.set("iamfaizankhalid")
                            name.set("Faizan Khalid")
                            url.set("https://github.com/iamfaizankhalid")
                        }
                    }
                    scm {
                        connection.set("scm:git:https://github.com/iamfaizankhalid/Mithaq.git")
                        developerConnection.set("scm:git:ssh://git@github.com/iamfaizankhalid/Mithaq.git")
                        url.set("https://github.com/iamfaizankhalid/Mithaq")
                    }
                }
            }
        }
    }
    val signingKey = providers.environmentVariable("MAVEN_SIGNING_KEY").orNull
    val signingPassword = providers.environmentVariable("MAVEN_SIGNING_PASSWORD").orNull
    if (!signingKey.isNullOrBlank() && !signingPassword.isNullOrBlank()) {
        signing {
            useInMemoryPgpKeys(signingKey, signingPassword)
            sign(publishing.publications["release"])
        }
    }
}
