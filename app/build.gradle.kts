plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// 构建出的 APK 记录「完整提交 SHA」。CI 会 checkout PR 的 head 提交，所以这里与 PR 页面显示的 SHA 一致。
// -PehTests=jvm：只跑纯 JVM 单测（构建门槛）；-PehTests=robolectric：只跑 Robolectric（独立任务）；不传：全部。
val ehTests: String? = providers.gradleProperty("ehTests").orNull
val robolectricClasses = listOf("*ClosedLoopRepositoryTest", "*EntryViewModelSaveFailureTest")
val unitResultsDir = layout.buildDirectory.dir("test-results/unit-${ehTests ?: "all"}")

val gitSha: String = providers.exec {
    commandLine("git", "rev-parse", "HEAD")
    isIgnoreExitValue = true
}.standardOutput.asText.map { it.trim().ifEmpty { "nogit" } }.getOrElse("nogit")

// 家庭正式版（release）签名：只从环境变量读取私有密钥，绝不进入仓库。没有这些变量 → release 不签名。
val releaseStoreFile: String? = System.getenv("EH_RELEASE_STORE_FILE")?.takeIf { it.isNotBlank() }
val releaseStorePassword: String? = System.getenv("EH_RELEASE_STORE_PASSWORD")
val releaseKeyAlias: String? = System.getenv("EH_RELEASE_KEY_ALIAS")
val releaseKeyPassword: String? = System.getenv("EH_RELEASE_KEY_PASSWORD")
val hasReleaseKey = releaseStoreFile != null && releaseStorePassword != null &&
    releaseKeyAlias != null && releaseKeyPassword != null
val publicTestKeystore: File = file("debug.keystore")
if (hasReleaseKey && file(releaseStoreFile!!).readBytes().contentEquals(publicTestKeystore.readBytes())) {
    throw GradleException("拒绝构建：EH_RELEASE_STORE_FILE 指向了仓库里的公开测试密钥。家庭正式版必须使用私有密钥。")
}

android {
    namespace = "top.haice.errorhunter.claude"
    compileSdk = 35
    // 固定 Build Tools 版本：apksigner/aapt2 的验签与徽章检查依赖它（scripts/verify-apk.sh 使用同一版本）。
    buildToolsVersion = "34.0.0"

    defaultConfig {
        applicationId = "top.haice.errorhunter.claude"
        minSdk = 24
        targetSdk = 34
        versionCode = 2
        versionName = "0.2.0-c1"
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ksp {
            arg("room.schemaLocation", "$projectDir/schemas")
            arg("room.incremental", "true")
        }
    }

    signingConfigs {
        // 公开的、非机密的测试密钥（已提交到仓库，任何人都能拿到）。
        // 只能签 .debug 测试包；绝不能签家庭正式版（verify-apk.sh 会在 CI 中检查）。
        create("publicTest") {
            storeFile = publicTestKeystore
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (hasReleaseKey) {
            create("familyRelease") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            // 独立包名：测试包永远不会覆盖或冒充家庭正式版。
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            signingConfig = signingConfigs.getByName("publicTest")
        }
        release {
            isMinifyEnabled = false
            // 没有私有密钥 → 不签名（产物是 app-release-unsigned.apk，不能安装）。
            signingConfig = if (hasReleaseKey) signingConfigs.getByName("familyRelease") else null
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets {
        // 同一份仓库层测试源码：JVM 上由 Robolectric 跑（src/test），模拟器上跑（src/androidTest）。
        getByName("test").java.srcDir("src/sharedTest/java")
        getByName("androidTest") {
            java.srcDir("src/sharedTest/java")
            assets.srcDir("$projectDir/schemas")
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
            all {
                // Robolectric 依赖（android-all）获取：显式指定 Maven Central，并打开日志以记录实际坐标/URL/HTTP 错误。
                it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
                it.systemProperty("robolectric.logging", "stdout")
                it.systemProperty("robolectric.logging.enabled", "true")
                when (ehTests) {
                    "jvm" -> robolectricClasses.forEach { c -> it.filter.excludeTestsMatching(c) }
                    "robolectric" -> robolectricClasses.forEach { c -> it.filter.includeTestsMatching(c) }
                }
                it.reports.junitXml.outputLocation.set(unitResultsDir)
                it.testLogging {
                    events("passed", "failed", "skipped")
                    showStandardStreams = true
                    showExceptions = true
                    showCauses = true
                    showStackTraces = true
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                }
            }
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = false
        xmlReport = true
        htmlReport = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.exifinterface)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation("androidx.compose.material:material-icons-core")

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.test.core)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.room.testing)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
}
