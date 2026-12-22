plugins {
    id("ivy.feature")
}

android {
    namespace = "com.ivy.sharedwallet"

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        buildConfigField("String", "GOOGLE_PICKER_API_KEY", "\"${pickerProperty("googlePickerApiKey")}\"")
        buildConfigField("String", "GOOGLE_CLOUD_PROJECT_NUMBER", "\"${pickerProperty("googleCloudProjectNumber")}\"")
    }
}

fun pickerProperty(name: String): String =
    providers.gradleProperty("ivy.$name").orNull
        ?: providers.environmentVariable(
            name.replace(Regex("([A-Z])"), "_$1").uppercase()
        ).orNull
        ?: ""

dependencies {
    implementation(projects.shared.base)
    implementation(projects.shared.data.core)
    implementation(projects.shared.ui.core)
    implementation(projects.shared.ui.navigation)

    implementation(libs.bundles.ktor)
    implementation(libs.bundles.room)
    implementation(libs.androidx.work)
    implementation(libs.androidx.security)
    implementation(libs.google.play.services.auth)

    testImplementation(libs.bundles.testing)
}
