import java.util.Properties

// 应用模块构建脚本
// 源码沿用仓库现有布局（app/src/main/...），Gradle 与 tools/build.sh 共用同一份清单/资源/代码
plugins {
    id("com.android.application")
}

// ---- 版本号：直接读 AndroidManifest.xml，避免两处维护 ----
val manifestFile = file("src/main/AndroidManifest.xml")
val manifestText = manifestFile.readText()
fun manifestAttr(name: String): String =
    Regex("android:$name=\"([^\"]+)\"").find(manifestText)?.groupValues?.get(1)
        ?: error("AndroidManifest.xml 缺少 android:$name")

// ---- 签名信息：优先读仓库根目录 keystore.properties（不入库），其次读环境变量 ----
// keystore.properties 示例见根目录 keystore.properties.example
val ksProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun ks(key: String, env: String): String? =
    ksProps.getProperty(key)?.takeIf { it.isNotBlank() } ?: System.getenv(env)?.takeIf { it.isNotBlank() }

val releaseStoreFile = ks("storeFile", "KEYSTORE")?.let { p ->
    val f = if (File(p).isAbsolute) File(p) else rootProject.file(p)
    if (f.exists()) f else null
}

android {
    // 清单里不再写 package（aapt2 手工构建由 tools/build.sh 注入）
    namespace = "com.workbuddy.cadviewer"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.workbuddy.cadviewer"
        minSdk = 24
        targetSdk = manifestAttr("targetSdkVersion").toInt()
        versionCode = manifestAttr("versionCode").toInt()
        versionName = manifestAttr("versionName")
    }

    signingConfigs {
        // 仅当提供了 release keystore（keystore.properties 或 KEYSTORE 环境变量）时才创建
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = ks("storePassword", "KS_PASS")
                    ?: error("已找到 keystore 但缺少密码：请设置 KS_PASS 或 keystore.properties 的 storePassword")
                keyAlias = ks("keyAlias", "KS_ALIAS") ?: error("缺少 keyAlias（KS_ALIAS）")
                keyPassword = ks("keyPassword", "KEY_PASS") ?: ks("storePassword", "KS_PASS")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            // 未配置 release keystore 时退回 debug 签名（与 tools/build.sh 行为一致）
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        debug {
            // 默认 debug 配置即可
        }
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("src/main/AndroidManifest.xml")
            java.setSrcDirs(listOf("src/main/java"))
            res.setSrcDirs(listOf("src/main/res"))
            assets.setSrcDirs(listOf("src/main/assets"))
            jniLibs.setSrcDirs(listOf("src/main/jniLibs"))
        }
    }

    compileOptions {
        // 与 tools/build.sh 的 javac -source 8 -target 8 保持一致
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    packaging {
        jniLibs {
            // 对应清单 android:extractNativeLibs="false"：.so 不压缩、按页对齐，安装时免解压
            useLegacyPackaging = false
        }
    }
}
