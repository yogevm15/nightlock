// A stand-in "blocked app" for e2e/run.sh: it can go picture-in-picture and into split screen.
// Build: ../../gradlew -p e2e/pipapp assembleDebug
plugins { id("com.android.application") version "9.5.3" }

android {
    namespace = "com.yogev.pipapp"
    compileSdk = 36
    defaultConfig { applicationId = "com.yogev.pipapp"; minSdk = 31; targetSdk = 36; versionCode = 1; versionName = "1" }
}
