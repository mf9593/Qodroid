/*
 * Podroid — Rootless Podman for Android
 *
 * A headless AArch64 QEMU micro-VM running Alpine Linux with Podman,
 * accessed via built-in serial terminal.
 */
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.ksp)
    alias(libs.plugins.hilt.android)
}

val podroidQemuVersion = providers.gradleProperty("podroidQemuVersion").get()
// Per-target versions. Both binaries come out of the same source tarball, so
// they normally match — but they are separate files that can be rebuilt
// independently, and the About page reports each one. Override either in
// gradle.properties when only one target was rebuilt.
val podroidQemuVersionAarch64 =
    providers.gradleProperty("podroidQemuVersionAarch64").getOrElse(podroidQemuVersion)
val podroidQemuVersionX8664 =
    providers.gradleProperty("podroidQemuVersionX8664").getOrElse(podroidQemuVersion)
// Keep the experimental Neptune/GPU 3D lab native libraries in the APK when
// they are staged locally; the app-side switch (QEMU settings -> Experimental
// GPU 3D) decides at runtime whether the default engine or the experimental
// engine is used. GitHub builds do not carry the local-only A840 Turnip
// binary, so absence of build/gpu3d/jniLibs simply produces the regular APK
// without the experimental switch. Pass -PauroraNeptuneLab=false to force a
// smaller APK, or -PauroraNeptuneLab=true to require the staged lab libs.
val neptuneProperty = providers.gradleProperty("auroraNeptuneLab").orNull
val neptuneJni = rootProject.file("build/gpu3d/jniLibs")
val neptuneLibsPresent = neptuneJni.resolve("arm64-v8a/libaurora-neptune-qemu.so").isFile
if (neptuneProperty == "true" && !neptuneLibsPresent) {
    error("Stage the GPU 3D lab libraries into build/gpu3d/jniLibs first (or omit -PauroraNeptuneLab=true)")
}
val neptuneLab = when (neptuneProperty) {
    "false" -> false
    "true" -> true
    else -> neptuneLibsPresent
}
if (neptuneProperty != "false" && !neptuneLibsPresent) {
    logger.lifecycle("GPU 3D lab libraries not staged in build/gpu3d/jniLibs; building regular APK without Neptune")
}

android {
    namespace = "com.pxkf.qodroid"
    ndkVersion = "27.3.13750724"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }
    if (neptuneLab) {
        sourceSets.getByName("debug").jniLibs.srcDir(neptuneJni)
        sourceSets.getByName("release").jniLibs.srcDir(neptuneJni)
    }

    defaultConfig {
        applicationId = "com.pxkf.qodroid"
        minSdk = 26
        targetSdk = 36
        versionCode = 43
        // Local experimental builds (with staged GPU 3D lab libs) get a visible
        // suffix so they are never confused with the standard GitHub release.
        versionName = if (neptuneLab) "2.1.0-Experimental" else "2.1.0"
        buildConfigField("String", "QEMU_VERSION", "\"$podroidQemuVersion\"")
        buildConfigField("String", "QEMU_VERSION_AARCH64", "\"$podroidQemuVersionAarch64\"")
        buildConfigField("String", "QEMU_VERSION_X86_64", "\"$podroidQemuVersionX8664\"")
        buildConfigField("boolean", "NEPTUNE_LAB", neptuneLab.toString())

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Only build for arm64-v8a — we target AArch64 Android devices exclusively
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    lint {
        // Compose's LocalContextGetResourceValueCall fires on
        // context.getString() inside click handlers. Those strings are read
        // when the user taps, not during composition, and following the current
        // configuration at that moment is the intent; keep the existing
        // pattern instead of hoisting a stale value into the composition.
        disable += "LocalContextGetResourceValueCall"
    }

    signingConfigs {
        create("release") {
            val storePath = (project.findProperty("PODROID_RELEASE_STORE_FILE") as? String)
            if (storePath != null && file(storePath).exists()) {
                storeFile     = file(storePath)
                storePassword = project.findProperty("PODROID_RELEASE_STORE_PASSWORD") as? String
                keyAlias      = project.findProperty("PODROID_RELEASE_KEY_ALIAS")      as? String
                keyPassword   = project.findProperty("PODROID_RELEASE_KEY_PASSWORD")   as? String
            }
        }
        // Fixed debug signing so debug APKs are signed identically across all
        // build environments, allowing adb install -r to overwrite-install
        // regardless of which machine produced the APK.
        getByName("debug") {
            storeFile     = file("debug.keystore")
            storePassword = "android"
            keyAlias      = "AndroidDebugKey"
            keyPassword   = "android"
        }
    }

    buildTypes {
        debug {
            isDebuggable = true
            isJniDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Suppress Kotlin future-compat warning about annotation targets (KT-73255)
    // and silence hiltViewModel deprecation until Hilt updates its own docs.
    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
        compilerOptions {
            freeCompilerArgs.addAll(
                "-Xannotation-default-target=param-property",
                "-nowarn"
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        // QEMU is an ELF executable packaged as libqemu-system-aarch64.so.
        // It must be extracted to disk so ProcessBuilder can execute it.
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    // Core
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)

    // Lifecycle & ViewModel
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    // Compose BOM — pins all Compose library versions
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.windowsizeclass)
    implementation(libs.androidx.compose.material.icons.extended)

    // Navigation
    implementation(libs.androidx.navigation.compose)

    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    // Coroutines
    implementation(libs.kotlinx.coroutines.android)

    // DataStore (app settings)
    implementation(libs.androidx.datastore.preferences)

    // Vendored Termux terminal emulator & view (MatanZ/termux-app:sixel4 — Sixel + iTerm2 image support)
    implementation(project(":terminal-emulator"))
    implementation(project(":terminal-view"))

    // Embedded PocketNT 0.6.0 (user-mode NT kernel) for running ARM64 Windows programs directly
    implementation(project(":pocketnt"))

    // HiddenApiBypass — exempts our process from Android 14+ reflection filtering
    // so we can call the @SystemApi VirtualMachineManager constructors via
    // reflection on devices where the dev-grant path holds (Pixel 8+ etc.).
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")

    // Testing
    testImplementation(libs.junit)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
