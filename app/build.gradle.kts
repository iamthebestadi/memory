import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signing details come from GitHub secrets, or from a private keystore.properties file on your computer.
val local = Properties().apply { rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
fun secret(env: String, name: String): String? = System.getenv(env)?.takeIf { it.isNotBlank() } ?: local.getProperty(name)?.takeIf { it.isNotBlank() }
val keyFile = secret("MEMORY_KEYSTORE_FILE", "storeFile")?.let { rootProject.file(it) }?.takeIf { it.exists() }

android {
    namespace = "com.symbiux.memory"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.symbiux.memory" // never change this: Android would see a different app
        minSdk = 30
        targetSdk = 36
        // GitHub counts builds by itself, so each new APK installs over the last one
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = "1.0.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (keyFile != null) create("mine") {
            storeFile = keyFile
            storePassword = secret("MEMORY_KEYSTORE_PASSWORD", "storePassword")
            keyAlias = secret("MEMORY_KEY_ALIAS", "keyAlias")
            keyPassword = secret("MEMORY_KEY_PASSWORD", "keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("mine")
        }
        // The test app has its own name and storage, so it never touches the real one
        debug {
            applicationIdSuffix = ".test"
            ndk { abiFilters += "x86_64" }
        }
    }

    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    packaging { resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/BC*") }
    testOptions { unitTests.isReturnDefaultValues = true }
    lint { checkReleaseBuilds = false; abortOnError = false }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation("com.google.crypto.tink:tink-android:1.18.0")            // encryption
    implementation("org.bouncycastle:bcprov-jdk18on:1.80")                  // Argon2id for the PIN
    implementation("net.zetetic:sqlcipher-android:4.10.0@aar")              // encrypted database
    implementation("androidx.sqlite:sqlite:2.2.0")                          // needed by SQLCipher
    implementation("androidx.annotation:annotation:1.9.1")
    implementation("androidx.media3:media3-transformer:1.8.0")              // video editing
    implementation("androidx.media3:media3-effect:1.8.0")
    implementation("androidx.media3:media3-common:1.8.0")
    implementation("com.google.android.gms:play-services-nearby:19.3.0")    // phone to phone
    implementation("com.google.zxing:core:3.5.3")                           // QR codes

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}

/** Stops the build if any library brings internet access into the app. */
abstract class NoInternet : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val manifest: RegularFileProperty
    @TaskAction fun check() {
        val text = manifest.get().asFile.readText()
        if (Regex("uses-permission[^>]*android\\.permission\\.INTERNET\"").containsMatchIn(text)) throw GradleException("INTERNET permission found in the final manifest. Memory must stay offline.")
        println("Checked: no INTERNET permission")
    }
}
androidComponents.onVariants { v ->
    val name = v.name.replaceFirstChar { it.uppercase() }
    val check = tasks.register<NoInternet>("check${name}NoInternet") { manifest.set(v.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST)) }
    tasks.matching { it.name == "assemble$name" }.configureEach { dependsOn(check) }
}
