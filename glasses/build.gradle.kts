plugins { id("com.android.application") }
android {
    namespace = "org.aixr.rokid.glasses"
    compileSdk = 37
    defaultConfig { applicationId = "org.aixr.rokid.glasses"; minSdk = 28; targetSdk = 32; versionCode = 7; versionName = "0.4.1" }
    sourceSets["main"].java.srcDir("../common")
    compileOptions { sourceCompatibility = JavaVersion.VERSION_11; targetCompatibility = JavaVersion.VERSION_11 }
}
dependencies { implementation(files("../libs/cxr-service-bridge-107.aar")); implementation("org.jetbrains.kotlin:kotlin-stdlib:2.2.10") }
