import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// one version for the whole repository
val shared = Properties().apply { rootDir.resolve("../gradle.properties").inputStream().use { load(it) } }

/** 0.2.0 -> 200 */
fun codeOf(version: String): Int = version.substringBefore('-').split('.').fold(0) { n, p -> n * 100 + p.toInt() }

val written: String = shared.getProperty("tegami.version")
check(shared.getProperty("tegami.versionCode") == codeOf(written).toString()) {
    "gradle.properties: tegami.versionCode has to be ${codeOf(written)} for version $written"
}
val tegamiVersion: String = providers.gradleProperty("tegami.version").getOrElse(written) // a test version, as in the main build

android {
    namespace = "i2p.tegami.android"
    compileSdk = 36

    defaultConfig {
        // Not the namespace: an ID under a domain of the author's, as F-Droid asks. It can never change.
        applicationId = "org.mhatta.tegami"
        minSdk = 26
        // An app that targets 37 may talk to another app over 127.0.0.1 only if both hold
        // USE_LOOPBACK_INTERFACE: raise this once the router apps do.
        targetSdk = 36
        versionCode = codeOf(tegamiVersion)
        versionName = tegamiVersion
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            // R8 leaves out the code and resources nothing uses; F-Droid's reviewers ask for it
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Left unsigned: apksigner signs it afterwards (README, "Releasing").
            // Otherwise the commit is written into the APK, which then differs between a clone and an archive.
            vcsInfo.include = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/shared"))

    packaging {
        resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/*.md", "org/bouncycastle/pqc/**/*.properties")
    }

    // F-Droid builds from source; a block of dependencies encrypted for Google is of no use there
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    lint {
        warningsAsErrors = true
        // new versions are for Dependabot, not for a build that worked yesterday
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
        allWarningsAsErrors = true
    }
}

// the built-in nodes of the plugin, and the licences to show
val sharedAssets = tasks.register<Sync>("sharedAssets") {
    from("../../tegami-plugin/src/plugin/builtin-nodes.txt", "../../LICENSE", "../../THIRD-PARTY.md", "../licenses/Apache-2.0.txt")
    into(layout.buildDirectory.dir("generated/shared"))
}
tasks.named("preBuild") { dependsOn(sharedAssets) }

dependencies {
    implementation(libs.tegami.client)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.compose)
    implementation(libs.exifinterface)
    implementation(libs.zxing.core)

    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}
