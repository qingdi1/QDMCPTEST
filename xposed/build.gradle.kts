plugins {
    alias(libs.plugins.android.library)
}

// 与 :app 共享同一个包名变量，构建期通过 BuildConfig 暴露给 XposedEntry。
val qdmcpApplicationId: String =
    (project.findProperty("QDMCP_APPLICATION_ID") as? String)?.takeIf { it.isNotBlank() }
        ?: "com.qingdi.qdunitymcp"

android {
    namespace = "com.qingdi.qdunitymcp.xposed"
    compileSdk = 34

    defaultConfig {
        minSdk = 24

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")

        buildConfigField(
            "String",
            "QDMCP_APPLICATION_ID",
            "\"$qdmcpApplicationId\""
        )
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.material)

    compileOnly(files("../app/libs/XposedApi-87.jar"))
    implementation("com.google.code.gson:gson:2.10.1")

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
