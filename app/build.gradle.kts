plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.weepwood.yuquecapture"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.weepwood.yuquecapture"
        minSdk = 29
        targetSdk = 35
        versionCode = 15
        versionName = "0.2.10"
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
}
