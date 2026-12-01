plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.skodamusic.app"
    compileSdk = 34
    ndkVersion = "26.3.11579264"

    val ciVersionCode = (project.findProperty("ciVersionCode") as String?)
        ?.toIntOrNull()
    val ciVersionName = (project.findProperty("ciVersionName") as String?)
        ?.trim()
        .orEmpty()
    val ciGitShortSha = (project.findProperty("ciGitShortSha") as String?)
        ?.trim()
        .orEmpty()
    val ciKugouMobile = (project.findProperty("ciKugouMobile") as String?)
        ?.trim()
        .orEmpty()

    val latestTag = runCatching {
        val process = ProcessBuilder("git", "describe", "--tags", "--abbrev=0")
            .directory(rootProject.projectDir)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText().trim()
        if (process.waitFor() == 0) output else ""
    }.getOrDefault("")
    val tagMatch = Regex("^v?(\\d+)\\.(\\d+)\\.(\\d+)$").find(latestTag)
    val fallbackVersionCode = tagMatch?.let {
        val major = it.groupValues[1].toIntOrNull() ?: return@let null
        val minor = it.groupValues[2].toIntOrNull() ?: return@let null
        val patch = it.groupValues[3].toIntOrNull() ?: return@let null
        major * 1_000_000 + minor * 1_000 + patch
    } ?: 1
    val fallbackVersionName = tagMatch?.let {
        "${it.groupValues[1]}.${it.groupValues[2]}.${it.groupValues[3]}"
    } ?: "0.1.0"

    defaultConfig {
        applicationId = "com.skodamusic.app"
        minSdk = 17
        targetSdk = 34
        versionCode = ciVersionCode ?: fallbackVersionCode
        versionName = if (ciVersionName.isNotEmpty()) ciVersionName else fallbackVersionName
        buildConfigField(
            "String",
            "GIT_SHORT_SHA",
            "\"${if (ciGitShortSha.isNotEmpty()) ciGitShortSha else "local"}\""
        )
        buildConfigField(
            "String",
            "KUGOU_AUTO_LOGIN_MOBILE",
            "\"${ciKugouMobile.replace("\"", "\\\"")}\""
        )
        multiDexEnabled = true

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        buildConfig = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    compileOptions {
        // Keep app bytecode/tooling conservative for Android 4.2.2 (API 17).
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    kotlinOptions {
        jvmTarget = "1.8"
    }
}

dependencies {
    // S3 baseline: lock legacy ExoPlayer branch for API17 target.
    // Preferred: 2.17.1 ; fallback: 2.16.1 (if compatibility issue found on device).
    val exoPlayerVersion = "2.17.1"

    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.multidex:multidex:2.0.1")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("com.google.android.exoplayer:exoplayer-core:$exoPlayerVersion")
    implementation("com.google.android.exoplayer:exoplayer-ui:$exoPlayerVersion")
    implementation("com.squareup.okhttp3:okhttp:3.12.13")
}
