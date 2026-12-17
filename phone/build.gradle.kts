plugins { id("com.android.application") }
android {
    namespace = "org.aixr.rokid.phone"
    compileSdk = 37
    defaultConfig { applicationId = "org.aixr.rokid.phone"; minSdk = 28; targetSdk = 35; versionCode = 23; versionName = "0.13.1"; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    sourceSets["main"].java.srcDir("../common")
    compileOptions { sourceCompatibility = JavaVersion.VERSION_11; targetCompatibility = JavaVersion.VERSION_11 }
}
dependencies {
    implementation(files("../libs/client-l-1.1.2.aar", "../libs/cxr-service-bridge-107.aar"))
    implementation("androidx.core:core-ktx:1.10.1")
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.2.10")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime:2.6.1")
    implementation("androidx.annotation:annotation-jvm:1.9.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test:runner:1.5.2")
}
val embedGlasses by tasks.registering(Copy::class) {
    dependsOn(":glasses:assembleDebug")
    from(project(":glasses").layout.buildDirectory.file("outputs/apk/debug/glasses-debug.apk"))
    into(layout.projectDirectory.dir("src/main/assets"))
    rename { "rokid-glasses.apk" }
}
tasks.named("preBuild") { dependsOn(embedGlasses) }
