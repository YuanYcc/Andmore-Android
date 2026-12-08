plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}
val prootOutput = layout.buildDirectory.dir("generated/proot")
val linuxToolsOutput = layout.buildDirectory.dir("generated/linux-tools")
val accountServerUrl = providers.gradleProperty("andmoreServerUrl").orElse(providers.environmentVariable("ANDMORE_SERVER_URL")).orElse("")
val prepareProot by tasks.registering(Exec::class) {
    val script = rootProject.layout.projectDirectory.file("scripts/prepare_proot.py")
    inputs.file(script)
    inputs.dir(rootProject.layout.projectDirectory.dir("scripts/linux-licenses"))
    outputs.dir(prootOutput)
    commandLine(if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3",
        script.asFile.absolutePath, prootOutput.get().asFile.absolutePath,
        layout.buildDirectory.dir("proot-cache").get().asFile.absolutePath)
}
val prepareLinuxTools by tasks.registering(Exec::class) {
    val script = rootProject.layout.projectDirectory.file("scripts/prepare_linux_tools.py")
    val lockfile = rootProject.layout.projectDirectory.file("scripts/linux-tools.lock")
    inputs.files(script, lockfile)
    outputs.dir(linuxToolsOutput)
    commandLine(if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3",
        script.asFile.absolutePath, linuxToolsOutput.get().asFile.absolutePath,
        layout.buildDirectory.dir("linux-package-cache").get().asFile.absolutePath, lockfile.asFile.absolutePath)
}
android {
    namespace = "ai.andmore"
    compileSdk = 35
    defaultConfig {
        applicationId = "ai.andmore"
        minSdk = 33
        targetSdk = 35
        versionCode = 34
        versionName = "1.2.6"
        val address = accountServerUrl.get().trim()
        require(address.isEmpty() || address.startsWith("https://") && address.none { it.isISOControl() })
        buildConfigField("String", "ACCOUNT_SERVER_URL", "\"${address.replace("\\", "\\\\").replace("\"", "\\\"")}\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    sourceSets.getByName("main").apply {
        jniLibs.srcDir(prootOutput.map { it.dir("jni") })
        assets.srcDir(prootOutput.map { it.dir("assets") })
        assets.srcDir(linuxToolsOutput)
    }
    packaging.jniLibs {
        useLegacyPackaging = true
        keepDebugSymbols.add("**/*.so")
    }
}
tasks.named("preBuild") { dependsOn(prepareProot, prepareLinuxTools) }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.04.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.commonmark:commonmark:0.24.0")
    implementation("org.apache.commons:commons-compress:1.27.1")
    constraints {
        implementation("org.apache.commons:commons-lang3:3.18.0") {
            because("Versions before 3.18.0 are affected by CVE-2025-48924")
        }
    }
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}

// Export the resolved runtime graph, including transitive Maven artifacts, for CI.
tasks.register("mavenRuntimeInventory") {
    group = "verification"
    description = "Write resolved Android runtime Maven dependencies as group:artifact:version."
    val report = layout.buildDirectory.file("reports/dependencies/maven-runtime.txt")
    outputs.file(report)
    outputs.upToDateWhen { false }
    doLast {
        val graph = configurations.getByName("releaseRuntimeClasspath").incoming.resolutionResult
        val unresolved = graph.allDependencies.filterIsInstance<org.gradle.api.artifacts.result.UnresolvedDependencyResult>()
        if (unresolved.isNotEmpty()) throw GradleException("Runtime inventory is incomplete: ${unresolved.size} unresolved dependencies")
        val modules = graph.allComponents.mapNotNull { component ->
            (component.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier)?.let {
                "${it.group}:${it.module}:${it.version}"
            }
        }.distinct().sorted()
        val file = report.get().asFile
        file.parentFile.mkdirs()
        file.writeText(modules.joinToString("\n", postfix = "\n"))
    }
}
