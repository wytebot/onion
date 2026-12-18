plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.dfox.onion"
    compileSdk = 35

    defaultConfig {
        // Same id as the Capacitor build, so this installs as an update to it.
        applicationId = "app.dfoxedac.vercel"
        minSdk = 26
        targetSdk = 35
        versionCode = (project.findProperty("onion.versionCode") as String?)?.toInt() ?: 37
        versionName = "2.0.0"
        val legal = (project.findProperty("onion.legalBaseUrl") as String?) ?: "https://YOUR-DOMAIN/legal/"
        buildConfigField("String", "LEGAL_BASE_URL", "\"$legal\"")
        fun prop(k: String) = (project.findProperty(k) as String?) ?: ""
        val api = prop("onion.apiBaseUrl").ifBlank { Regex("^(https?://[^/]+)").find(legal)?.value ?: "" }.trimEnd('/')
        buildConfigField("String", "API_BASE_URL", "\"$api\"")
        buildConfigField("String", "FIREBASE_API_KEY", "\"${prop("onion.firebaseApiKey")}\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"${prop("onion.googleWebClientId")}\"")
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_shared") } }
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }

    buildTypes {
        release {
            if (defaultConfig.buildConfigFields["LEGAL_BASE_URL"]?.value?.contains("YOUR-DOMAIN") == true) {
                // Fail loudly rather than ship a release with dead legal links.
                gradle.taskGraph.whenReady {
                    if (hasTask(":app:assembleRelease") || hasTask(":app:bundleRelease"))
                        throw GradleException("Set onion.legalBaseUrl in gradle.properties before building a release.")
                }
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
        prefab = true   // Oboe ships its headers/libs as a prefab package
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.oboe:oboe:1.9.1")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
    // Milestone 3: Firebase Auth + Credential Manager (Google sign-in); Milestone 4: Play Billing.
}
