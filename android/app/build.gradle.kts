import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// one version for the whole repository
val tegamiVersion: String = Properties().run {
    rootDir.resolve("../gradle.properties").inputStream().use { load(it) }
    getProperty("tegami.version")
}

android {
    namespace = "i2p.tegami.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "i2p.tegami.android"
        minSdk = 26
        // An app that targets 37 may talk to another app over 127.0.0.1 only if both hold
        // USE_LOOPBACK_INTERFACE: raise this once the router apps do.
        targetSdk = 36
        // 0.2.0 -> 200
        versionCode = tegamiVersion.substringBefore('-').split('.').fold(0) { n, p -> n * 100 + p.toInt() }
        versionName = tegamiVersion
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/builtinNodes"))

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

// the built-in nodes of the plugin
val builtinNodes = tasks.register<Copy>("builtinNodes") {
    from("../../tegami-plugin/src/plugin/builtin-nodes.txt")
    into(layout.buildDirectory.dir("generated/builtinNodes"))
}
tasks.named("preBuild") { dependsOn(builtinNodes) }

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
    implementation(libs.zxing.core)

    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}
