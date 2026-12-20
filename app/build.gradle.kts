plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.wycstudios.runner.android"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.wycstudios.runner.android"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.androidx.compose.material3.adaptive.layout)
    implementation(libs.androidx.compose.material3.adaptive.navigation)
    implementation(libs.androidx.window)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.bouncycastle.bcprov)
    implementation(libs.curve25519.elisabeth)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

val ghostty = layout.buildDirectory.dir("ghostty")
abstract class BuildTerminalTask : Exec() {
    @get:OutputDirectory
    abstract val jni: DirectoryProperty
}

val buildTerminal = tasks.register<BuildTerminalTask>("buildTerminal") {
    inputs.files(rootProject.file("scripts/build-ghostty.sh"), fileTree("src/main/terminal/native"))
    jni.set(ghostty.map { it.dir("jni") })
    environment("ANDROID_HOME", androidComponents.sdkComponents.sdkDirectory.get().asFile)
    commandLine("bash", rootProject.file("scripts/build-ghostty.sh"), "android", ghostty.get().asFile)
}
androidComponents.onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildTerminal, BuildTerminalTask::jni)
}

val buildHostTerminal by tasks.registering(Exec::class) {
    dependsOn(buildTerminal)
    inputs.files(rootProject.file("scripts/build-ghostty.sh"), fileTree("src/main/terminal/native"))
    outputs.file(ghostty.map { it.file("host/${System.mapLibraryName("runner_vt")}") })
    environment("JAVA_HOME", System.getProperty("java.home"))
    commandLine("bash", rootProject.file("scripts/build-ghostty.sh"), "host", ghostty.get().asFile)
}
tasks.withType<Test>().configureEach {
    dependsOn(buildHostTerminal)
    inputs.files(buildHostTerminal)
    systemProperty("java.library.path", ghostty.get().dir("host").asFile.absolutePath)
}
