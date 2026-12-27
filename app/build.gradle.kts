plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
// Public configuration only. The GitHub App secret lives solely in auth-service.
val notesAuthHost = providers.gradleProperty("notesAuthHost").orNull?.ifBlank { null } ?: "notes-auth.invalid"
val notesAppSlug = providers.gradleProperty("notesAppSlug").orElse("").get()
require(notesAuthHost.matches(Regex("[a-z0-9][a-z0-9.-]*[.][a-z]{2,}")) &&
    notesAuthHost.length<=253 && notesAuthHost !in setOf("api.github.com","github.com") &&
    notesAuthHost.split(".").all { it.length in 1..63 && !it.startsWith("-") && !it.endsWith("-") })
require(notesAppSlug.matches(Regex("[a-z0-9-]{0,100}")))
require((notesAuthHost == "notes-auth.invalid") == notesAppSlug.isEmpty()) {
    "Set both notesAuthHost and notesAppSlug, or omit both"
}

android {
    buildFeatures { buildConfig = true }
    namespace = "com.weepwood.yuquecapture"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.weepwood.yuquecapture"
        minSdk = 29
        targetSdk = 35
        versionCode = 17
        versionName = "0.4.0-dev"
        buildConfigField("String", "NOTES_AUTH_HOST", "\"$notesAuthHost\"")
        buildConfigField("String", "NOTES_APP_SLUG", "\"$notesAppSlug\"")
        manifestPlaceholders["notesAuthHost"] = notesAuthHost
        manifestPlaceholders["notesLoginEnabled"] = notesAppSlug.isNotEmpty().toString()
        testInstrumentationRunner = "com.weepwood.yuquecapture.ReliabilityRunner"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildTypes { debug { applicationIdSuffix = ".debug" }; release { isMinifyEnabled = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") } }
}
dependencies {
    implementation("androidx.work:work-runtime:2.10.0")
    implementation("org.jsoup:jsoup:1.18.3")
    testImplementation("junit:junit:4.13.2")
    // Real HTTP framing and disconnects on an isolated loopback TLS server, test APK only.
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
}
