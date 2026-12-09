plugins {
    alias(libs.plugins.nearby.android.library)
    alias(libs.plugins.nearby.android.compose)
}

android { namespace = "app.nearby.core.designsystem" }

dependencies {
    api(project(":core:model"))
    api(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.androidx.core.ktx)
}
