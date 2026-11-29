import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Signing details live outside the repo. Point LOKI_SIGNING (env) or -PlokiSigning
// at a properties file with storeFile, storePassword, keyAlias, keyPassword.
val signingFile: File? = (findProperty("lokiSigning") as String? ?: System.getenv("LOKI_SIGNING"))
    ?.let { file(it) }?.takeIf { it.exists() }
val signingProps = Properties().apply { signingFile?.inputStream()?.use { load(it) } }

android {
    namespace = "com.loki.agent"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.loki.agent"
        minSdk = 29
        targetSdk = 35
        versionCode = 3
        versionName = "1.2"
        // the offline model only runs on 64-bit ARM phones
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_static")
                // use a local llama.cpp checkout instead of downloading it: -PlokiLlamaDir=/path
                (findProperty("lokiLlamaDir") as String?)?.let { arguments += "-DLOKI_LLAMA_DIR=$it" }
            }
        }
    }

    ndkVersion = "27.2.12479018"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        if (signingFile != null) {
            create("release") {
                storeFile = file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (signingFile != null) signingConfig = signingConfigs.getByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // Robolectric normally downloads its android jar in the middle of the test run,
            // which kept failing on CI. Gradle fetches it up front instead (see copyRobolectricJars).
            it.systemProperty("robolectric.offline", "true")
            it.systemProperty("robolectric.dependency.dir", layout.buildDirectory.dir("robolectric-jars").get().asFile.absolutePath)
            it.dependsOn("copyRobolectricJars")
            // optional: run the llama.cpp wrapper on this machine (see LocalLlmHostTest)
            (findProperty("lokiLlmLib") as String?)?.let { v -> it.systemProperty("loki.llm.hostlib", v) }
            (findProperty("lokiLlmModel") as String?)?.let { v -> it.systemProperty("loki.llm.model", v) }
        }
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}

// The android jars Robolectric 4.14 asks for (sdk 34 for our tests, sdk 35 it loads as well).
// Two configurations because Gradle would otherwise keep only the newer version.
val robolectricSdk34 by configurations.creating
val robolectricSdk35 by configurations.creating
dependencies {
    robolectricSdk34("org.robolectric:android-all-instrumented:14-robolectric-10818077-i7")
    robolectricSdk35("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")
}
tasks.register<Copy>("copyRobolectricJars") {
    from(robolectricSdk34, robolectricSdk35)
    into(layout.buildDirectory.dir("robolectric-jars"))
}
