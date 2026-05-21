import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
}

// =====================================================================
// 子应用包名（applicationId）总开关：
// 在根目录 gradle.properties 里设置 QDMCP_APPLICATION_ID 即可一键切换。
// 这里同时驱动：
//   - android.applicationId
//   - BuildConfig.APPLICATION_ID（HttpServer 用作上报给主应用的 packagename）
//   - 构建期同步替换 templates/qd_mcp_init.json 里的 id 字段，再合入 assets
// =====================================================================
val qdmcpApplicationId: String =
    (project.findProperty("QDMCP_APPLICATION_ID") as? String)?.takeIf { it.isNotBlank() }
        ?: "com.qingdi.qdunitymcp"

android {
    // namespace 跟随源码目录写死，与 applicationId 解耦：
    // applicationId 可以随便改，源码 package 不用动。
    namespace = "com.qingdi.qdunitymcp"
    compileSdk = 34

    defaultConfig {
        applicationId = qdmcpApplicationId
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters.addAll(listOf("armeabi-v7a", "arm64-v8a"))
        }
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    packaging {
        resources {
            excludes += listOf(
                "**/*.kotlin_metadata",
                "**/*.proto",
                "**/annotations/**",
                "**/META-INF/*.kotlin_module",
                "**/META-INF/*.version",
                "**/META-INF/services/**"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
}

// ---------------------------------------------------------------------
// 用 templates/qd_mcp_init.json 作为模板，把 ${QDMCP_APPLICATION_ID} 占位符
// 替换成实际 applicationId，输出到 build 目录后通过 addGeneratedSourceDirectory
// 合入 assets。这样源文件干干净净留占位符，APK 里则写入真实包名。
// ---------------------------------------------------------------------
abstract class SyncMcpInitTask : DefaultTask() {
    @get:InputFile
    @get:org.gradle.api.tasks.PathSensitive(PathSensitivity.RELATIVE)
    abstract val template: RegularFileProperty

    @get:Input
    abstract val applicationId: org.gradle.api.provider.Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun run() {
        val src = template.get().asFile
        val dst = outputDir.get().asFile.resolve("qd_mcp_init.json")
        dst.parentFile.mkdirs()
        val replaced = src.readText(Charsets.UTF_8)
            .replace("\${QDMCP_APPLICATION_ID}", applicationId.get())
        dst.writeText(replaced, Charsets.UTF_8)
    }
}

val syncMcpInit = tasks.register<SyncMcpInitTask>("syncMcpInit") {
    template.set(file("src/main/templates/qd_mcp_init.json"))
    applicationId.set(qdmcpApplicationId)
    outputDir.set(layout.buildDirectory.dir("generated/qdmcp-assets"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(
            taskProvider = syncMcpInit,
            wiredWith = SyncMcpInitTask::outputDir
        )
    }
}

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.material)

    // Xposed模块依赖
    implementation(project(":xposed"))

    // Xposed API - 使用compileOnly确保不打包进APK
    compileOnly(files("libs/XposedApi-87.jar"))

    // 纯 Java 的 NanoHttpd HTTP 服务器
    implementation("org.nanohttpd:nanohttpd:2.3.1")

    // Gson for JSON处理
    implementation("com.google.code.gson:gson:2.10.1")

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
