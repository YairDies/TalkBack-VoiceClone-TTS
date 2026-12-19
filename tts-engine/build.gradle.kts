plugins {
    id("com.android.library")
}

android {
    namespace = "com.talkbackvoiceclone.tts"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
        buildConfigField("String", "LITERT_VERSION", "\"2.2.0\"")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    // LiteRT 2.2.0: CompiledModel + TensorBuffer + the CPU/GPU accelerator libraries.
    // This is the artifact used by the official Audio8-TTS Android sample.
    implementation("com.google.ai.edge.litert:litert:2.2.0")

    testImplementation("junit:junit:4.13.2")
}
