import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.kotlin.serialization)
}

// Hilt 2.61's processor bundles a kotlin-metadata-jvm that stops at metadata 2.4.0.
// Kotlin 2.5 emits 2.5.0 metadata, and the default aggregating task (hiltJavaCompile*)
// fails while reading it. Force the metadata library to this project's Kotlin version.
// https://github.com/google/dagger/issues/5415
configurations.configureEach {
    resolutionStrategy.force(libs.kotlin.metadata.jvm)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localPropertiesFile.inputStream().use { localProperties.load(it) }
}

fun cloudConfigValue(name: String): String {
    val fromGradle = (findProperty(name) as String?)?.trim()?.takeIf { it.isNotEmpty() }
    val fromEnv = System.getenv(name)?.trim()?.takeIf { it.isNotEmpty() }
    val fromLocal = localProperties.getProperty(name)?.trim()?.takeIf { it.isNotEmpty() }
    return fromGradle ?: fromEnv ?: fromLocal ?: ""
}

fun String.toJavaStringLiteral(): String = buildString {
    append('"')
    for (ch in this@toJavaStringLiteral) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '$' -> append('\\').append('$')
            else -> append(ch)
        }
    }
    append('"')
}

android {
    namespace = "dev.andreicosovan.tempustrace"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.andreicosovan.tempustrace"
        minSdk = 34
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Empty defaults keep CI and a fresh clone building. Set real values in
        // local.properties, a Gradle -P property, or the environment.
        buildConfigField(
            "String",
            "API_BASE_URL",
            cloudConfigValue("API_BASE_URL").toJavaStringLiteral()
        )
        buildConfigField(
            "String",
            "GOOGLE_WEB_CLIENT_ID",
            cloudConfigValue("GOOGLE_WEB_CLIENT_ID").toJavaStringLiteral()
        )
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
    sourceSets.named("androidTest") {
        assets.directories.add("$projectDir/schemas")
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
    }
    buildToolsVersion = "36.0.0"
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.lifecycle.livedata.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.navigation.fragment.ktx)
    implementation(libs.androidx.navigation.ui.ktx)
    implementation(libs.material)
    
    // Room dependencies. room-ktx is an empty artifact since Room 2.7; its APIs
    // (including withTransaction) ship in room-runtime.
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)

    // DataStore
    implementation(libs.androidx.datastore.preferences)
    
    // Hilt
    implementation(libs.hilt.android)
    //implementation(libs.javapoet)
    ksp(libs.hilt.android.compiler)
    
    // For Hilt ViewModel integration
    implementation(libs.androidx.hilt.navigation.fragment)
    ksp(libs.androidx.hilt.compiler)

    // Cloud sync
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.okhttp)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.google.id)

    testImplementation(libs.junit)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.robolectric)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.androidx.work.testing)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
