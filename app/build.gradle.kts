import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("jacoco")
    id("io.gitlab.arturbosch.detekt")
}
apply(plugin = "com.efs.sdk.plugin")

android {
    namespace = "io.github.aixtin.nyral"
    compileSdk = 36

    // 正式签名（keystore.properties 不入库，密码不硬编码）
    val keystoreProps = rootProject.file("keystore.properties")
    val hasReleaseKey = keystoreProps.exists()
    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                val p = Properties()
                keystoreProps.inputStream().use { p.load(it) }
                storeFile = file(p.getProperty("storeFile"))
                storePassword = p.getProperty("storePassword")
                keyAlias = p.getProperty("keyAlias")
                keyPassword = p.getProperty("keyPassword")
            }
        }
    }

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        buildConfigField("String", "UMENG_MESSAGE_SECRET", "\"${System.getenv("UMENG_PUSH_MESSAGE_SECRET") ?: ""}\"")
        manifestPlaceholders["UMENG_MESSAGE_SECRET"] = System.getenv("UMENG_PUSH_MESSAGE_SECRET") ?: ""
        manifestPlaceholders["appLabel"] = "Nyral"

        applicationId = "io.github.aixtin.nyral"
        minSdk = 31
        targetSdk = 36
        versionCode = 187
        versionName = "2.26.1"
        // 崩溃上报 token 构建时注入(local.properties 不入库); 空串时禁用上报鉴权将 401
        val crashProps = rootProject.file("local.properties")
        val crashToken = Properties().apply {
            if (crashProps.exists()) crashProps.inputStream().use { load(it) }
        }.getProperty("crashToken", "")
        if (crashToken.isEmpty()) {
            logger.warn("crashToken missing in local.properties — crash reporting disabled (empty token)")
        } else if (crashToken == "local-dev-placeholder") {
            // 2026-11-06: 占位符会让服务端一律 401(本次"2 天零上报/2.9.x 全无上报"的直接原因), 构建时显式喊出来
            logger.warn("crashToken 仍是占位符 local-dev-placeholder — 本包崩溃上报会全部 401 被拒")
        }
        buildConfigField("String", "CRASH_TOKEN", "\"" + crashToken + "\"")
        ndk {
            abiFilters += listOf(project.findProperty("nyralAbi") as String? ?: "arm64-v8a")
        }
    }

    buildTypes {
        debug {
            // 真机共存调试(仅在 -PdbgSuffix 时生效, 默认包名不变):
            // 用于在装有正式 release 的设备上并行安装 debug 构建, 免卸载丢数据
            if (project.hasProperty("dbgSuffix")) {
                applicationIdSuffix = ".dbg"
                versionNameSuffix = "-dbg"
                // 共存测试包桌面上能跟正式版分清
                manifestPlaceholders["appLabel"] = "Nyral 测试"
            }
            // L2 验证用: 以正式签名打包 debug 构建, 覆盖安装到正式包上可保留 uid 与 root 授权
            if (project.hasProperty("signDebugRelease") && hasReleaseKey) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            // 安全审查修复(2026-10-03): release 开启 R8 压缩+混淆+优化
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("release")
        }
    }

    lint {
        // 2026-10-06: 存量 lint error 冻结进 baseline, 仅新增问题使 CI 失败
        baseline = file("lint-baseline.xml")
    }


    packaging {
        resources {
            // 2026-12-19: 不再排除 LICENSE/NOTICE —— Apache/MIT/BSD/MPL 都要求声明跟二进制走,
            // 此前 APK 里只剩一份 publicsuffix 的 NOTICE。重名的 NOTICE 合并、LICENSE 取一份,
            // 完整清单与闭源/非自由成分的边界见仓库根 THIRD_PARTY_NOTICES.md。
            excludes += setOf(
                "META-INF/versions/**",
                "META-INF/DEPENDENCIES"
            )
            merges += setOf("META-INF/NOTICE", "META-INF/NOTICE.txt", "META-INF/NOTICE.md")
            pickFirsts += setOf("META-INF/LICENSE", "META-INF/LICENSE.txt", "META-INF/LICENSE.md")
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // 2026-11-16: 启动冒烟用 Robolectric 需要真实资源与合并后的 manifest
        unitTests.isIncludeAndroidResources = true
    }

    // 随机化 fuzz 轮数透传(2026-11-06): 默认 2 万轮走常规 CI, nightly 用 -Dnyral.fuzz.iters=200000 深度扫
    tasks.withType<Test>().configureEach {
        systemProperty("nyral.fuzz.iters", System.getProperty("nyral.fuzz.iters", "20000"))
        // 2026-11-16: Robolectric 运行时要从 Maven Central 拉 android-all-instrumented(~145MB),
        // 国内网络常被 TLS 中断(SSLHandshakeException)导致整轮单测失败。
        // 加 -Probolectric.localM2=true 时改用本机 ~/.m2/repository 离线解析; CI 不传即走默认下载。
        if (project.hasProperty("robolectric.localM2")) {
            systemProperty("robolectric.offline", "true")
            // 注意: Robolectric 离线模式按"扁平文件名"查找(<dir>/android-all-instrumented-<ver>.jar),
            // 不是 maven 的目录树; -Probolectric.depDir 指向已摊平软链的目录
            systemProperty(
                "robolectric.dependency.dir",
                (project.findProperty("robolectric.depDir") as String?)
                    ?: (System.getProperty("user.home") + "/.m2/repository")
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}


// 友盟APM插件配置(EfsExtension 字段为包私有且无 setter, 用反射赋值; 实例可能被 Gradle 装饰, 用原始类取字段)
// 跑单元测试时关闭字节码注入: 注入的页面追踪调用在 Robolectric 下抛 IncompatibleClassChangeError
configure<com.efs.sdk.plugin.EfsExtension> {
    val efsCls = com.efs.sdk.plugin.EfsExtension::class.java
    val runningUnitTests = gradle.startParameter.taskNames.any { it.lowercase().contains("test") }
    efsCls.getDeclaredField("enable").apply { isAccessible = true }.set(this, !runningUnitTests)
    efsCls.getDeclaredField("whiteList").apply { isAccessible = true }.set(this, listOf("io.github.aixtin.nyral"))
    efsCls.getDeclaredField("blackList").apply { isAccessible = true }.set(this, listOf<String>())
}

dependencies {
    // 安全审查修复(2026-10-03): 安全相关库升级到最新稳定版(jsch/commons-compress/bcprov/xz 均有 CVE 历史)
    implementation("com.squareup.okhttp3:okhttp:4.12.1") // 2026-11-29: 统一 HTTP 栈, 逐步替换散落的 HttpURLConnection
    implementation("com.github.mwiede:jsch:0.2.26")
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("org.tukaani:xz:1.12")
    implementation("com.github.junrar:junrar:7.6.1") // 2026-12-19: 7.6.0 受 CVE-2026-97370(RarVM 无限循环)/CVE-2026-86071(目录逃逸) 影响
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    // 2026-12-29 atin 批准: PDFBox-Android(Apache 2.0, 基于 PDFBox 2.0.27) 按 xref 跳页抽字,
    // 自研 PdfTextExtractor 从头扫描 706 页书读第 600 页约 80 秒; 自研留作兜底。
    // 排除传递的 bcprov-jdk15to18(旧版), 与已有 bcprov-jdk18on 类重名会撞 duplicate class。
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") {
        exclude(group = "org.bouncycastle", module = "bcprov-jdk15to18")
    }
    implementation("org.mozilla:rhino:1.7.15.1") // 2026-12-19: CVE-2025-66453(toFixed 吃满 CPU)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.26.0")
    // 排除 markwon 传递的旧版 commonmark(com.atlassian.commonmark:0.13, 类包名同为 org.commonmark),
    // 换 org.commonmark 0.21: 渲染核心分段依赖 sourceSpans(0.21 才有), 与青春版同方案
    implementation("io.noties.markwon:core:4.6.2") {
        exclude(group = "com.atlassian.commonmark")
    }
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("io.noties.markwon:ext-strikethrough:4.6.2") {
        exclude(group = "com.atlassian.commonmark")
    }
    implementation("io.noties.markwon:ext-tables:4.6.2") {
        exclude(group = "com.atlassian.commonmark")
    }
    implementation("org.commonmark:commonmark:0.21.0")
    implementation("org.commonmark:commonmark-ext-gfm-tables:0.21.0")
    implementation("org.commonmark:commonmark-ext-gfm-strikethrough:0.21.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    // coroutines 1.10+ 需 Kotlin 2.x 编译器, 项目为 1.9, 保持 1.8.1 兼容
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    testImplementation("junit:junit:4.13.2")
    // 2026-11-16: 冷启动冒烟(LauncherSmokeTest) —— 无模拟器环境下的"能打开"验证
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("org.json:json:20231013")
    testImplementation("org.hamcrest:hamcrest-core:1.3")
    implementation("com.umeng.umsdk:common:10.0.2")
    implementation("com.umeng.umsdk:asms:1.8.7.2")
    implementation("com.umeng.umsdk:apm:2.1.0")
    implementation("com.umeng.umsdk:push:7.0.4")
}

tasks.register<JacocoReport>("jacocoTestReport") {
    dependsOn("testDebugUnitTest")
    group = "verification"
    description = "Generate Jacoco HTML/XML report for pure-function classes (all package)"
    reports {
        html.required.set(true)
        xml.required.set(true)
        csv.required.set(false)
    }
    classDirectories.setFrom(files("$buildDir/tmp/kotlin-classes/debug"))
    sourceDirectories.setFrom(files("src/main/java"))
    executionData.setFrom(files("$buildDir/jacoco/testDebugUnitTest.exec"))
}

// 2026-10-15: Detekt 静态分析; baseline 冻结存量问题, 仅新增问题使构建失败
detekt {
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    baseline = rootProject.file("config/detekt/detekt-baseline.xml")
    buildUponDefaultConfig = true
    parallel = true
}
