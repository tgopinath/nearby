plugins {
    alias(libs.plugins.nearby.android.library)
    alias(libs.plugins.nearby.hilt)
    alias(libs.plugins.nearby.room)
    alias(libs.plugins.kotlin.serialization)
}

android { namespace = "app.nearby.core.data" }

dependencies {
    api(project(":core:model"))
    api(libs.kotlinx.coroutines.android)
    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization)
    api(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.core.ktx)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
