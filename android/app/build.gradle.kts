plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

android {
    namespace = "dev.jigar.buddeck"
    compileSdk = 34
    defaultConfig { applicationId = "dev.jigar.buddeck"; minSdk = 28; targetSdk = 34; versionCode = 11; versionName = "1.7" }
    // The release key is not in the repository. Without it, builds are signed with the usual debug key,
    // which installs fine but cannot update an app that came from the Releases page.
    val keyFile = file("buddeck.p12")
    if (keyFile.exists()) signingConfigs.create("own") {
        storeFile = keyFile; storeType = "PKCS12"; keyAlias = "buddeck"
        val secret = System.getenv("ANDROID_KEY_PASSWORD") ?: "buddeck"; storePassword = secret; keyPassword = secret
    }
    buildTypes { release { signingConfig = signingConfigs.findByName("own") ?: signingConfigs.getByName("debug") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // the real JSON reader; plain unit tests only get Android stubs
    testImplementation("org.robolectric:robolectric:4.14.1")
}
