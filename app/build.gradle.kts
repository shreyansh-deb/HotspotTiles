plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.syp.hotspottiles"
    compileSdk = 35
    buildToolsVersion = "34.0.0"

    defaultConfig {
        applicationId = "com.syp.hotspottiles"
        minSdk = 33
        targetSdk = 35
        versionCode = 2
        versionName = "1.0.1"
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

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        aidl = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("com.github.MuntashirAkon:sun-security-android:1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
}

// On ARM64 Android hosts, SDK build-tools/34.0.0/aidl is x86-64; delegate to native ARM64 aidl.
val nativeAidl = file("/data/user/0/com.agy/files/usr/bin/aidl")
if (System.getProperty("os.arch") == "aarch64" && nativeAidl.canExecute()) {
    tasks.withType<com.android.build.gradle.tasks.AidlCompile>().configureEach {
        val aidlTask = this
        val aidlExePath = nativeAidl.absolutePath
        actions.clear()
        doLast {
            val outDir = aidlTask.sourceOutputDir.get().asFile
            outDir.mkdirs()
            val frameworkAidl = aidlTask.getAidlFrameworkProvider().get().absolutePath
            val includeArgs = (aidlTask.sourceDirs.get().map { it.asFile } + aidlTask.importDirs.files)
                .filter { it.exists() }
                .distinctBy { it.absolutePath }
                .map { "-I${it.absolutePath}" }
            aidlTask.sourceFiles.get().files.filter { it.extension == "aidl" }.forEach { aidlFile ->
                val cmd = listOf(
                    aidlExePath,
                    "-p$frameworkAidl",
                    "-o${outDir.absolutePath}",
                ) + includeArgs + listOf(aidlFile.absolutePath)
                val process = ProcessBuilder(cmd).redirectErrorStream(true).start()
                val output = process.inputStream.bufferedReader().readText()
                val exit = process.waitFor()
                if (exit != 0) {
                    throw GradleException("aidl failed (exit=$exit) for ${aidlFile.name}:\n$output")
                }
            }
        }
    }
}
