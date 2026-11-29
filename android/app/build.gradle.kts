import java.io.File

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android { namespace = "com.clipmesh.android"; compileSdk = 35
    buildToolsVersion = "35.0.0"
    defaultConfig { testInstrumentationRunner = "com.clipmesh.android.SecurityInstrumentation"; applicationId = "com.clipmesh.android"; minSdk = 31; targetSdk = 35; versionCode = 20; versionName = "0.6.4" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.all { it.systemProperty("clipmesh.projectRoot", rootProject.projectDir.parentFile.absolutePath); it.systemProperty("clipmesh.dotnet", System.getenv("CLIPMESH_DOTNET") ?: "dotnet") } }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (providers.gradleProperty("previewSigning").orNull == "true") signingConfig = signingConfigs.getByName("debug")
        }
    }
}
// Generate standard Binder stubs using relative source/output paths. This avoids
// the SDK compiler's Windows ANSI dependency-file issue in a Chinese project path.
val clipboardBinders = tasks.register("generateClipboardBinders") {
    inputs.files(fileTree("src/main/aidl"))
    outputs.dir(layout.buildDirectory.dir("generated/clipmesh-binders"))
    doLast {
        val executable = File(android.sdkDirectory, "build-tools/${android.buildToolsVersion}/aidl" + (if (System.getProperty("os.name").startsWith("Windows")) ".exe" else ""))
        for (name in listOf("IClipboardCallback", "IClipboardBridge")) {
            project.exec {
                workingDir(projectDir)
                val separator = File.separator
                fun local(path: String) = path.replace("/", separator)
                commandLine(executable.absolutePath, "-p${android.sdkDirectory}/platforms/android-35/framework.aidl",
                    "-I" + local("src/main/aidl"), "-o" + local("build/generated/clipmesh-binders"), local("src/main/aidl/com/clipmesh/android/$name.aidl"))
            }
        }
    }
}
android.sourceSets.getByName("main").java.srcDir(layout.buildDirectory.dir("generated/clipmesh-binders"))
tasks.named("preBuild").configure { dependsOn(clipboardBinders) }
dependencies {
    implementation("androidx.core:core:1.13.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.83")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

val legalAssets = tasks.register<Copy>("generateLegalAssets") {
    from(listOf("PRIVACY.md", "LICENSE", "THIRD-PARTY-NOTICES.md").map { rootProject.projectDir.parentFile.resolve(it) })
    from(rootProject.projectDir.parentFile.resolve("licenses")) { into("licenses") }
    into(layout.buildDirectory.dir("generated/legal-assets/legal"))
}
android.sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/legal-assets"))
tasks.named("preBuild").configure { dependsOn(legalAssets) }
