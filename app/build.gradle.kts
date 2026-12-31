plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val BASE_VERSION_CODE = 2
val BASE_COMMIT_COUNT = 51

val currentCommitCount: Int? = runCatching {
    val process = ProcessBuilder("git", "rev-list", "--count", "HEAD")
        .directory(rootProject.projectDir)
        .redirectErrorStream(true)
        .start()
    val output = process.inputStream.bufferedReader().use { it.readText().trim() }
    if (process.waitFor() == 0) output.toIntOrNull() else null
}.getOrNull()

val patch = currentCommitCount?.let { (it - BASE_COMMIT_COUNT).coerceAtLeast(0) } ?: 1

val generatedAssetsDir = layout.buildDirectory.dir("generated/genshinAssets")

val syncGenshinAssets = tasks.register<Sync>("syncGenshinAssets") {
    from(rootProject.file("7.Assets")) {
        include("7.1.materials/**", "7.2.trees/**", "7.5.ui_icons/**")
        include("7.3.wood_catalog.json", "7.4.materials_catalog.json")
    }
    into(generatedAssetsDir)
}

android {
    namespace = "com.genshin.bot"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.genshin.bot"
        minSdk = 24
        targetSdk = 34
        versionCode = BASE_VERSION_CODE + patch
        versionName = "1.1.$patch"
    }

    buildFeatures {
        buildConfig = true
    }

    sourceSets {
        getByName("main") {
            assets.srcDir(generatedAssetsDir)
        }
    }

    val releaseKeystoreFile = file("release.jks")
    signingConfigs {
        create("release") {
            if (releaseKeystoreFile.exists()) {
                storeFile = releaseKeystoreFile
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (releaseKeystoreFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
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

    kotlinOptions {
        jvmTarget = "17"
    }

    applicationVariants.all {
        val variantName = name
        val vName = versionName
        outputs.all {
            (this as? com.android.build.gradle.internal.api.BaseVariantOutputImpl)?.outputFileName =
                "GenshinBot-v$vName-$variantName.apk"
        }
    }
}

tasks.matching {
    it.name == "preBuild" || (it.name.startsWith("merge") && it.name.endsWith("Assets"))
}.configureEach {
    dependsOn(syncGenshinAssets)
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    testImplementation("junit:junit:4.13.2")
}
