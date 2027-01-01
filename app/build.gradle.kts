import java.util.Base64
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing. Nothing secret is stored here or in gradle.properties: pass the keystore location and passwords with
// -P properties or ONION_KEYSTORE_* environment variables (see READY-CHECKLIST.md). Debug builds never need them.
val releaseKeystore: String? = (project.findProperty("onion.keystoreFile") as String?) ?: System.getenv("ONION_KEYSTORE_FILE")
fun releaseSecret(prop: String, env: String): String? = (project.findProperty(prop) as String?) ?: System.getenv(env)

// A release build must be signed with a real keystore and its passwords, or it is refused before anything compiles.
// Covers every task that produces a release artifact (assemble, bundle, install, package), not only the two names above.
val rootProjectRef = project
gradle.taskGraph.whenReady {
    val releaseRequested = allTasks.any { t ->
        t.project == rootProjectRef && t.name.endsWith("Release") &&
            listOf("assemble", "bundle", "install", "package").any { t.name.startsWith(it) }
    }
    if (releaseRequested) {
        val problems = mutableListOf<String>()
        val ks = releaseKeystore?.takeIf { it.isNotBlank() }
        if (ks == null) problems += "set onion.keystoreFile in gradle.properties or ONION_KEYSTORE_FILE in the environment"
        else {
            val f = rootProjectRef.file(ks)
            if (!f.isFile || f.length() == 0L) problems += "keystore file is missing or empty: $ks"
        }
        if (releaseSecret("onion.keystorePassword", "ONION_KEYSTORE_PASSWORD").isNullOrBlank()) problems += "ONION_KEYSTORE_PASSWORD is not set"
        if (releaseSecret("onion.keyAlias", "ONION_KEY_ALIAS").isNullOrBlank()) problems += "ONION_KEY_ALIAS is not set"
        if (releaseSecret("onion.keyPassword", "ONION_KEY_PASSWORD").isNullOrBlank()) problems += "ONION_KEY_PASSWORD is not set"
        if (problems.isNotEmpty())
            throw GradleException("Release build refused, it would be unsigned or unusable:\n  - " + problems.joinToString("\n  - ") + "\nNever commit the keystore or its passwords.")
    }
}

// Firebase config. The app expects google-services.json (or google.json) in the PROJECT ROOT, next to settings.gradle.kts.
// The Firebase web API key and the Google web client id are read from it, so they are no longer copied by hand.
// gradle.properties (onion.firebaseApiKey / onion.googleWebClientId) is only a fallback for debug and CI builds without the file.
// A release build (assembleRelease / bundleRelease) refuses to run without a matching file.
val appId = "com.onion001.studio"
val googleConfigFile: File? = listOf("google-services.json", "google.json").map { rootProject.file(it) }.firstOrNull { it.isFile }
val googleClient: Map<*, *>? = googleConfigFile?.let { f ->
    val root = groovy.json.JsonSlurper().parse(f) as? Map<*, *>
    (root?.get("client") as? List<*>)?.filterIsInstance<Map<*, *>>()?.firstOrNull {
        ((it["client_info"] as? Map<*, *>)?.get("android_client_info") as? Map<*, *>)?.get("package_name") == appId
    }
}
val googleApiKey: String? = ((googleClient?.get("api_key") as? List<*>)?.firstOrNull() as? Map<*, *>)?.get("current_key") as? String
val googleWebClientId: String? = (googleClient?.get("oauth_client") as? List<*>)?.filterIsInstance<Map<*, *>>()
    ?.firstOrNull { it["client_type"].toString() == "3" }?.get("client_id") as? String
if (googleConfigFile == null) logger.warn("google-services.json not found in the project root. Google sign-in uses gradle.properties values; a release build will fail.")
else if (googleClient == null) {
    // A file that is present but registered for another package silently fell back to gradle.properties, which belong to a different
    // Firebase project, so Google sign-in failed with no obvious reason. Stop the build and say exactly what is wrong.
    val found = (groovy.json.JsonSlurper().parse(googleConfigFile) as? Map<*, *>)?.get("client").let { it as? List<*> }.orEmpty().filterIsInstance<Map<*, *>>()
        .mapNotNull { ((it["client_info"] as? Map<*, *>)?.get("android_client_info") as? Map<*, *>)?.get("package_name") as? String }
    throw GradleException("${googleConfigFile.name} has no Android app for package '$appId'. It only has: ${found.ifEmpty { listOf("(none)") }.joinToString()}.\n" +
        "In Firebase console > Project settings > Your apps, add an Android app with exactly '$appId' and this build's SHA-1 and SHA-256 " +
        "(run ./gradlew signingReport), enable Google under Authentication > Sign-in method, then download google-services.json again into the project root.")
}

// Crash reporting (Java/Kotlin and C++) is switched on only when a matching Firebase file exists.
// The Google plugin reads it from the module folder, so the root file is copied there.
if (googleClient != null) {
    googleConfigFile!!.copyTo(file("google-services.json"), overwrite = true)
    apply(plugin = "com.google.gms.google-services")
    apply(plugin = "com.google.firebase.crashlytics")
    dependencies {
        add("implementation", platform("com.google.firebase:firebase-bom:33.7.0"))
        add("implementation", "com.google.firebase:firebase-crashlytics")
        add("implementation", "com.google.firebase:firebase-crashlytics-ndk")
    }
}

android {
    namespace = "com.dfox.onion"
    signingConfigs {
        // Fixed debug key. CI runners otherwise create a new random one on every run, so the SHA-1
        // never matches Firebase and Google sign-in reports "No Google account was offered".
        getByName("debug") {
            // Kept as text: a binary keystore gets damaged when uploaded through a phone or web editor.
            storeFile = layout.buildDirectory.file("debug.keystore").get().asFile.apply {
                parentFile.mkdirs()
                writeBytes(Base64.getMimeDecoder().decode(file("debug.keystore.b64").readText()))
            }
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            if (!releaseKeystore.isNullOrBlank()) {
                storeFile = file(releaseKeystore)
                storePassword = releaseSecret("onion.keystorePassword", "ONION_KEYSTORE_PASSWORD")
                keyAlias = releaseSecret("onion.keyAlias", "ONION_KEY_ALIAS")
                keyPassword = releaseSecret("onion.keyPassword", "ONION_KEY_PASSWORD")
            }
        }
    }
    compileSdk = 35

    defaultConfig {
        applicationId = appId
        minSdk = 26
        targetSdk = 35
        versionCode = (project.findProperty("onion.versionCode") as String?)?.toInt() ?: 38
        versionName = "2.1.0"
        val legal = (project.findProperty("onion.legalBaseUrl") as String?) ?: "https://YOUR-DOMAIN/legal/"
        buildConfigField("String", "LEGAL_BASE_URL", "\"$legal\"")
        fun prop(k: String) = (project.findProperty(k) as String?) ?: ""
        val api = prop("onion.apiBaseUrl").ifBlank { Regex("^(https?://[^/]+)").find(legal)?.value ?: "" }.trimEnd('/')
        buildConfigField("String", "API_BASE_URL", "\"$api\"")
        buildConfigField("String", "FIREBASE_API_KEY", "\"${googleApiKey ?: prop("onion.firebaseApiKey")}\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"${googleWebClientId ?: prop("onion.googleWebClientId")}\"")
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_shared") } }
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }

    buildTypes {
        release {
            signingConfig = if (releaseKeystore.isNullOrBlank()) null else signingConfigs.getByName("release")
            if (defaultConfig.buildConfigFields["LEGAL_BASE_URL"]?.value?.contains("YOUR-DOMAIN") == true) {
                // Fail loudly rather than ship a release with dead legal links.
                gradle.taskGraph.whenReady {
                    if (hasTask(":app:assembleRelease") || hasTask(":app:bundleRelease"))
                        throw GradleException("Set onion.legalBaseUrl in gradle.properties before building a release.")
                }
            }
            if (googleClient == null || googleApiKey.isNullOrBlank() || googleWebClientId.isNullOrBlank()) {
                gradle.taskGraph.whenReady {
                    if (hasTask(":app:assembleRelease") || hasTask(":app:bundleRelease"))
                        throw GradleException("Put google-services.json for package $appId in the project root (next to settings.gradle.kts). It must contain an api_key and a web oauth client (client_type 3).")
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
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.oboe:oboe:1.9.3")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    testImplementation("junit:junit:4.13.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
    // Milestone 3: Firebase Auth + Credential Manager (Google sign-in); Milestone 4: Play Billing.
}
