import java.util.Properties

plugins {
    alias(libs.plugins.nearby.android.application)
    alias(libs.plugins.nearby.android.compose)
    alias(libs.plugins.nearby.hilt)
    alias(libs.plugins.kotlin.serialization)
}

// Firebase (FCM, Analytics, Crashlytics) is wired only when google-services.json is present.
val hasFirebase = file("google-services.json").exists()
if (hasFirebase) {
    apply(plugin = "com.google.gms.google-services")
    apply(plugin = "com.google.firebase.crashlytics")
}

// Public client values come from secrets.properties (git-ignored) or ~/.gradle/gradle.properties. Never server secrets.
val secrets = Properties().apply { rootProject.file("secrets.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
fun secret(name: String): String = (secrets.getProperty(name) ?: (findProperty(name) as String?)).orEmpty()

android {
    namespace = "app.nearby"
    defaultConfig {
        applicationId = "app.nearby"
        versionCode = 2
        versionName = "1.1.0"
        buildConfigField("String", "SUPABASE_URL", "\"${secret("nearby.supabaseUrl")}\"")
        buildConfigField("String", "SUPABASE_ANON_KEY", "\"${secret("nearby.supabaseAnonKey")}\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"${secret("nearby.googleWebClientId")}\"")
        buildConfigField("String", "PREMIUM_PRODUCT_ID", "\"${secret("nearby.premiumProductId").ifBlank { "nearby_premium" }}\"")
        buildConfigField("boolean", "HAS_MAPS_KEY", "${secret("nearby.mapsApiKey").isNotBlank()}")
        buildConfigField("boolean", "HAS_FIREBASE", "$hasFirebase")
        manifestPlaceholders["mapsApiKey"] = secret("nearby.mapsApiKey")
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            val store = secret("release.storeFile")
            if (store.isNotBlank()) {
                signingConfig = signingConfigs.create("release") {
                    storeFile = file(store)
                    storePassword = secret("release.storePassword")
                    keyAlias = secret("release.keyAlias")
                    keyPassword = secret("release.keyPassword")
                }
            }
        }
    }
    testOptions.unitTests.all { it.systemProperty("robolectric.logging.enabled", "false") }
}

dependencies {
    implementation("com.google.android.play:app-update:2.1.0")
    implementation(project(":core:model"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:data"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.browser)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.play.services)

    implementation(libs.maps.compose)
    implementation(libs.maps.compose.utils)
    implementation(libs.play.services.maps)
    implementation(libs.play.services.location)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services)
    implementation(libs.googleid)
    implementation(libs.billing.ktx)
    implementation(libs.zxing.core)                    // draws the pass QR code on the device
    implementation(libs.play.services.code.scanner)    // Google code scanner: no camera permission, scanning UI from Play services

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation(libs.firebase.analytics)
    implementation(libs.firebase.crashlytics)

    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.work.testing)
}
