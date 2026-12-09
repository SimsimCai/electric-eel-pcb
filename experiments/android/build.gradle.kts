plugins { id("com.android.application") version "9.1.0" }

android {
    namespace = "lab.rcprobe"
    compileSdk = 36
    defaultConfig {
        applicationId = "lab.rcprobe"
        minSdk = 24
        targetSdk = 35
    }
    sourceSets["main"].assets.srcDirs("../p0/page", "build/eda-assets")
}

dependencies { implementation("androidx.webkit:webkit:1.15.0") }
