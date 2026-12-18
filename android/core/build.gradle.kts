import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(libs.androidx.sqlite)
    implementation(libs.kotlinx.serialization.json)
    // QR codes from the Mac's pairing page. Works without Google Play services.
    implementation(libs.zxing.core)

    testImplementation(libs.junit)
    // The JVM build of the bundled driver ships desktop natives, so the store runs in unit tests.
    testImplementation(libs.androidx.sqlite.bundled)
}

// Shared content lives with the Mac app. Tests read the same files the APK bundles.
tasks.test {
    systemProperty("wordbank.dir", rootProject.file("../app/Sources/IELTSStudio/WordBank").absolutePath)
    // Optional: a copy of the Mac app's study.db for MacDatabaseTest.
    providers.gradleProperty("mac.studydb").orNull?.let { systemProperty("mac.studydb", it) }
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    testLogging.showStandardStreams = true
}
