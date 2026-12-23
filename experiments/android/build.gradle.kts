plugins { id("com.android.application") version "9.1.0" }

val preview = providers.gradleProperty("eelPreview").orNull == "true"

android {
    namespace = "lab.rcprobe"
    compileSdk = 36
    buildToolsVersion = "36.1.0"
    defaultConfig {
        applicationId = "lab.rcprobe"
        versionCode = 3
        versionName = "0.1.0-beta.3"
        minSdk = 24
        targetSdk = 35
    }
    buildTypes {
        create("online") {
            initWith(getByName("debug"))
            applicationIdSuffix = if (preview) ".preview" else ".online"
            if (preview) {
                isDebuggable = false
                signingConfig = null
                isMinifyEnabled = true
                isShrinkResources = true
                proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "preview-rules.pro")
            }
            matchingFallbacks += "debug"
        }
    }
    sourceSets["main"].assets.srcDirs("../p0/page", "build/eda-assets")
    if (preview) packaging.resources.excludes += "org/fusesource/jansi/internal/native/**"
}

androidComponents.beforeVariants(androidComponents.selector().withBuildType("online")) {
    it.minSdk = 26
}

dependencies {
    implementation("androidx.webkit:webkit:1.15.0")
    "onlineImplementation"("ai.koog:agents-core:1.4.0")
    "onlineImplementation"("ai.koog:prompt-executor-deepseek-client:1.4.0-beta")
    "onlineImplementation"("ai.koog:http-client-ktor:1.4.0")
    "onlineImplementation"("io.ktor:ktor-client-okhttp:3.3.3")
}
