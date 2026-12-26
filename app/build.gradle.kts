plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

val openh264Version = "2.6.0"

// Auto-download OpenH264 from Cisco's official binary releases
tasks.register("downloadOpenH264") {
    val openh264Dir = file("src/main/cpp/openh264")
    
    doLast {
        // Cisco's official binary URLs - only arm64-v8a for BYD cars
        val abiMap = mapOf(
            "arm64-v8a" to "http://ciscobinary.openh264.org/libopenh264-${openh264Version}-android-arm64.8.so.bz2"
            // Removed armeabi-v7a to reduce APK size
        )
        
        abiMap.forEach { (abi, url) ->
            val libDir = file("${openh264Dir}/lib/${abi}")
            libDir.mkdirs()
            
            val soFile = file("${libDir}/libopenh264.so")
            if (!soFile.exists()) {
                println("Downloading OpenH264 ${openh264Version} for ${abi}...")
                val bzFile = file("${libDir}/temp.bz2")
                
                try {
                    ant.invokeMethod("get", mapOf("src" to url, "dest" to bzFile.absolutePath))
                    if (bzFile.exists() && bzFile.length() > 1000) {
                        ant.invokeMethod("bunzip2", mapOf("src" to bzFile.absolutePath))
                        file("${libDir}/temp").renameTo(soFile)
                        println("✓ OpenH264 downloaded for ${abi}")
                    }
                } catch (e: Exception) {
                    println("⚠ Download failed: ${e.message}")
                }
            }
        }
        
        // Download headers from Cisco's GitHub
        val includeDir = file("${openh264Dir}/include/wels")
        includeDir.mkdirs()
        listOf("codec_api.h", "codec_app_def.h", "codec_def.h", "codec_ver.h").forEach { h ->
            val f = file("${includeDir}/${h}")
            if (!f.exists()) {
                try {
                    ant.invokeMethod("get", mapOf(
                        "src" to "https://raw.githubusercontent.com/cisco/openh264/v${openh264Version}/codec/api/wels/${h}",
                        "dest" to f.absolutePath
                    ))
                } catch (e: Exception) { }
            }
        }
    }
}

tasks.matching { it.name.contains("CMake") || it.name.contains("ExternalNative") }.configureEach {
    dependsOn("downloadOpenH264", "downloadOpenCV", "downloadFastCam")
}

// OpenCV-mobile version for surveillance module (minimal build, ~3MB vs ~20MB)
// https://github.com/nihui/opencv-mobile
val opencvMobileVersion = "4.10.0"
tasks.register("downloadOpenCV") {
    val opencvDir = file("src/main/cpp/opencv")
    
    doLast {
        val libDir = file("${opencvDir}/lib/arm64-v8a")
        libDir.mkdirs()
        val includeDir = file("${opencvDir}/include")
        
        // opencv-mobile uses static library (.a)
        val staticLib = file("${libDir}/libopencv_core.a")
        
        if (!staticLib.exists()) {
            println("Downloading opencv-mobile ${opencvMobileVersion} for Android...")
            
            // Correct URL format: /releases/download/vVERSION/
            val zipUrl = "https://github.com/nihui/opencv-mobile/releases/download/v${opencvMobileVersion}/opencv-mobile-${opencvMobileVersion}-android.zip"
            val zipFile = file("${opencvDir}/opencv-mobile-android.zip")
            
            try {
                // Download opencv-mobile
                println("Downloading from: $zipUrl")
                ant.invokeMethod("get", mapOf(
                    "src" to zipUrl,
                    "dest" to zipFile.absolutePath
                ))
                
                if (zipFile.exists() && zipFile.length() > 100000) {
                    println("Extracting opencv-mobile (${zipFile.length() / 1024 / 1024}MB)...")
                    
                    ant.invokeMethod("unzip", mapOf(
                        "src" to zipFile.absolutePath,
                        "dest" to opencvDir.absolutePath
                    ))
                    
                    // List extracted contents for debugging
                    opencvDir.listFiles()?.forEach { println("  Found: ${it.name}") }
                    
                    // opencv-mobile extracts to opencv-mobile-VERSION-android/
                    val extractedDir = file("${opencvDir}/opencv-mobile-${opencvMobileVersion}-android")
                    
                    if (extractedDir.exists()) {
                        // Copy arm64-v8a static libs
                        val extractedLibDir = file("${extractedDir}/arm64-v8a/lib")
                        if (extractedLibDir.exists()) {
                            extractedLibDir.listFiles()?.forEach { f ->
                                println("  Copying lib: ${f.name}")
                                f.copyTo(file("${libDir}/${f.name}"), overwrite = true)
                            }
                            println("✓ opencv-mobile libraries copied")
                        } else {
                            println("⚠ Lib dir not found: ${extractedLibDir}")
                        }
                        
                        // Copy headers
                        val extractedInclude = file("${extractedDir}/arm64-v8a/include")
                        if (extractedInclude.exists()) {
                            if (includeDir.exists()) includeDir.deleteRecursively()
                            extractedInclude.copyRecursively(includeDir, overwrite = true)
                            println("✓ opencv-mobile headers copied")
                        } else {
                            println("⚠ Include dir not found: ${extractedInclude}")
                        }
                        
                        // Cleanup
                        zipFile.delete()
                        extractedDir.deleteRecursively()
                        
                        println("✓ opencv-mobile ${opencvMobileVersion} installed (~3MB vs ~20MB)")
                    } else {
                        println("⚠ Extracted dir not found: ${extractedDir}")
                        println("  Available: ${opencvDir.listFiles()?.map { it.name }}")
                    }
                } else {
                    println("⚠ Download failed or file too small: ${zipFile.length()} bytes")
                }
            } catch (e: Exception) {
                println("⚠ opencv-mobile download failed: ${e.message}")
                e.printStackTrace()
            }
        } else {
            println("✓ opencv-mobile found at ${libDir}")
        }
    }
}

// Check surveillance dependencies before build
tasks.register("checkSurveillanceDeps") {
    dependsOn("downloadOpenCV", "downloadFastCam")
}

// Ensure fast_cam precompiled binaries are present before CMake build
tasks.register("downloadFastCam") {
    val jniLib = file("src/main/jniLibs/arm64-v8a/libfast_cam_client.so")
    val assetBin = file("src/main/assets/dilink5/fast_cam_capture")
    val header = file("src/main/cpp/include/fast_cam_bridge.h")

    doLast {
        if (!jniLib.exists() || !assetBin.exists() || !header.exists()) {
            val relArchive = rootProject.file("releases/surfmate_fast_cam_release.tar.gz")
            val localArchive = if (relArchive.exists()) relArchive else rootProject.file("frame_grabber_light/release/surfmate_fast_cam_release.tar.gz")
            val altLocal = rootProject.file("frame_grabber_light/fast_cam_capture")

            if (localArchive.exists()) {
                println("Extracting fast_cam binaries from local release archive: ${localArchive.absolutePath}")
                ant.invokeMethod("untar", mapOf(
                    "src" to localArchive.absolutePath,
                    "dest" to layout.buildDirectory.dir("fast_cam_unpack").get().asFile.absolutePath,
                    "compression" to "gzip"
                ))
                val tempDir = layout.buildDirectory.dir("fast_cam_unpack").get().asFile
                val unpackedLib = file("${tempDir}/jniLibs/arm64-v8a/libfast_cam_client.so")
                if (unpackedLib.exists()) {
                    jniLib.parentFile.mkdirs()
                    unpackedLib.copyTo(jniLib, overwrite = true)
                }
                val unpackedBin = file("${tempDir}/bin/fast_cam_capture")
                if (unpackedBin.exists()) {
                    assetBin.parentFile.mkdirs()
                    unpackedBin.copyTo(assetBin, overwrite = true)
                }
                val unpackedH = file("${tempDir}/include/fast_cam_bridge.h")
                if (unpackedH.exists()) {
                    header.parentFile.mkdirs()
                    unpackedH.copyTo(header, overwrite = true)
                }
                println("✓ fast_cam binaries unpacked and configured successfully")
            } else if (altLocal.exists()) {
                println("Copying fast_cam binaries from local fast_cam_capture directory...")
                val libSrc = file("${altLocal}/jniLibs/arm64-v8a/libfast_cam_client.so")
                val binSrc = file("${altLocal}/bin/fast_cam_capture")
                val hSrc = file("${altLocal}/include/fast_cam_bridge.h")
                if (libSrc.exists()) {
                    jniLib.parentFile.mkdirs()
                    libSrc.copyTo(jniLib, overwrite = true)
                }
                if (binSrc.exists()) {
                    assetBin.parentFile.mkdirs()
                    binSrc.copyTo(assetBin, overwrite = true)
                }
                if (hSrc.exists()) {
                    header.parentFile.mkdirs()
                    hSrc.copyTo(header, overwrite = true)
                }
                println("✓ fast_cam binaries synchronized from source project")
            } else {
                println("fast_cam-Binaries fehlen - bitte releases/surfmate_fast_cam_release.tar.gz bereitstellen (kein Download)")
                val releaseUrl = ""  // kein Download fremder Binaries
                val dlFile = layout.buildDirectory.file("surfmate_fast_cam_release.tar.gz").get().asFile
                dlFile.parentFile.mkdirs()
                try {
                    ant.invokeMethod("get", mapOf("src" to releaseUrl, "dest" to dlFile.absolutePath))
                    if (dlFile.exists() && dlFile.length() > 1000) {
                        ant.invokeMethod("untar", mapOf(
                            "src" to dlFile.absolutePath,
                            "dest" to layout.buildDirectory.dir("fast_cam_unpack").get().asFile.absolutePath,
                            "compression" to "gzip"
                        ))
                        val tempDir = layout.buildDirectory.dir("fast_cam_unpack").get().asFile
                        file("${tempDir}/jniLibs/arm64-v8a/libfast_cam_client.so").copyTo(jniLib, overwrite = true)
                        file("${tempDir}/bin/fast_cam_capture").copyTo(assetBin, overwrite = true)
                        file("${tempDir}/include/fast_cam_bridge.h").copyTo(header, overwrite = true)
                        println("✓ fast_cam binaries downloaded and configured successfully")
                    }
                } catch (e: Exception) {
                    println("⚠ Could not download fast_cam binaries: ${e.message}")
                }
            }
        } else {
            println("✓ fast_cam precompiled binaries present")
        }
    }
}


// 0.1.43.23 Wächter: Unit-Tests dürfen kein Android-Wurzelverzeichnis /storage auf dem Testlaufwerk anlegen.
// Unter Windows landet ein mkdirs("/storage/emulated/0/...") (etwa über StorageManager.getInstance()) im
// Wurzelverzeichnis des Laufwerks, danach löst VolumeAliasTest seine Pfade dorthin auf und wird rot.
// storageWurzelWaechter läuft nach jedem Unit-Testlauf, auch wenn Tests rot sind (finalizedBy), und schlägt
// fehl, wenn der Ordner vorher fehlte und nachher da ist. Lag er schon vorher da, gibt es nur eine Warnung.
// Am App-Code ändert das nichts.
val storageWurzel: File = projectDir.toPath().root.resolve("storage").toFile()
val storageVorTestlauf = mutableMapOf<String, Boolean>()
val storageWurzelWaechter = tasks.register("storageWurzelWaechter") {
    description = "Schlägt fehl, wenn ein Unit-Test /storage im Wurzelverzeichnis des Testlaufwerks angelegt hat"
    doLast {
        val neu = storageVorTestlauf.filterValues { vorher: Boolean -> !vorher }.keys
        if (neu.isNotEmpty() && storageWurzel.exists()) {
            throw GradleException(
                "Ein Unit-Test (${neu.joinToString()}) hat ${storageWurzel} angelegt (Android-Pfad /storage auf " +
                    "dem Testlaufwerk). Den Test so ändern, dass er nicht den echten StorageManager-Singleton baut " +
                    "(Muster: testutil.StorageManagerAttrappe).")
        }
    }
}
tasks.withType<Test>().configureEach {
    doFirst {
        val vorher = storageWurzel.exists()
        storageVorTestlauf[name] = vorher
        if (vorher) {
            logger.warn("WARNUNG: ${storageWurzel} liegt schon vor dem Testlauf da; VolumeAliasTest kann deshalb rot werden.")
        }
    }
    finalizedBy(storageWurzelWaechter)
}

// Task to extract web assets to /data/local/tmp/web on device
// Run: ./gradlew :app:extractWebAssets
tasks.register("extractWebAssets") {
    description = "Extracts web assets from APK to /data/local/tmp/web on connected device"
    group = "deployment"
    
    doLast {
        val webSrcDir = file("src/main/assets/web")
        if (!webSrcDir.exists()) {
            println("⚠ No web assets found at ${webSrcDir}")
            return@doLast
        }
        
        println("Extracting web assets to device...")
        
        // Create target directory
        exec {
            commandLine("adb", "shell", "mkdir", "-p", "/data/local/tmp/web/shared")
        }
        exec {
            commandLine("adb", "shell", "mkdir", "-p", "/data/local/tmp/web/local")
        }
        
        // Push files. The device path has to use forward slashes whatever the
        // host separator is, or a Windows run pushes files literally named
        // "local\live-view.html" and never updates the real nested ones.
        webSrcDir.walkTopDown().filter { it.isFile }.forEach { file ->
            val relativePath = file.relativeTo(webSrcDir).invariantSeparatorsPath
            val targetPath = "/data/local/tmp/web/${relativePath}"
            println("  → ${relativePath}")
            exec {
                commandLine("adb", "push", file.absolutePath, targetPath)
            }
        }
        
        println("✓ Web assets extracted to /data/local/tmp/web/")
    }
}

android {
    signingConfigs {
        // Panoptes: EIN fester Schlüssel für lokale und CI-Builds (Zertifikat SHA-256 02d5a37b…7d8006).
        // CI legt den Keystore ab und setzt PANOPTES_KEYSTORE; lokal gilt der Android-Debug-Keystore.
        create("panoptes") {
            storeFile = file(System.getenv("PANOPTES_KEYSTORE")
                ?: (System.getProperty("user.home") + "/.android/debug.keystore"))
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            storeFile = file(System.getenv("KEYSTORE_FILE") ?: "release.jks")
            storePassword = System.getenv("KEYSTORE_PASSWORD") ?: ""
            keyPassword = System.getenv("KEY_PASSWORD") ?: ""
            keyAlias = System.getenv("KEY_ALIAS") ?: "key0"
        }
    }
    namespace = "at.greenchili.surfmate"
    compileSdk = 36

    buildToolsVersion = "36.0.0"
    ndkVersion = "26.1.10909125"

    defaultConfig {
        applicationId = "at.greenchili.surfmate"
        // minSdk=28 required for Image.getHardwareBuffer() — the ImageReader
        // zero-copy camera path uses it to bypass SurfaceFlinger throttling.
        // targetSdk pinned at 25 to keep app_process daemon behavior stable
        // (newer targetSdks tighten background restrictions).
        minSdk = 28
        targetSdk = 25
        // Release identity is the build's TRUE self-identity (BuildConfig), used
        // by AppUpdater.getInstalledVersion() => "<channel>-v<versionName>" and
        // every surface that falls back to it (About row, post-update toast,
        // /status when VERSION_FILE is absent). It MUST track the real shipped
        // release, otherwise BuildConfig goes stale against the GitHub builds
        // (the "About shows 26.0 / version mismatch" class of bugs). Driven by
        // Gradle properties so the release/diagnose pipeline stamps the real
        // value (e.g. `-PsurfmateVersionName=27.4 -PsurfmateVersionCode=12`)
        // without a source edit per release; the defaults track the current
        // rolling head so a plain local build is still accurate.
        versionCode = (project.findProperty("surfmateVersionCode") as? String)?.toIntOrNull() ?: 141
        versionName = (project.findProperty("surfmateVersionName") as? String) ?: "0.1.43.57"
        // The public release identity is separate from Android's versionName:
        // versionName intentionally stays semver-only for compatibility, while
        // users must still be able to distinguish stable and test artifacts.
        // release.yml stamps both values from the immutable Git tag.
        val releaseChannel = (project.findProperty("surfmateReleaseChannel") as? String) ?: "entwicklung"
        val releaseLabel = (project.findProperty("surfmateReleaseLabel") as? String) ?: versionName.orEmpty()
        buildConfigField("String", "RELEASE_CHANNEL", "\"${releaseChannel.replace("\"", "")}\"")
        buildConfigField("String", "RELEASE_LABEL", "\"${releaseLabel.replace("\"", "")}\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        
        // Note: abiFilters removed - using splits.abi instead for size optimization

        externalNativeBuild { cmake { cppFlags += "-std=c++17" } }

        // Default diagnostics fields (overridden per buildType). LOG_CAPTURE gates the
        // in-app log capture (the former LOG_UPLOAD_URL Worker upload is removed in 0.1.9). OFF by default
        // OFF/empty by default (release/debug); diagnose flips them on. Restored from
        // the working build's generated BuildConfig (default-config fields).
        buildConfigField("boolean", "LOG_CAPTURE", "false")
        // 0.1.15 (Kern 8): Entwicklungs-Stand unabhängig von android:debuggable. Die Auto-/Release-APKs sind
        // debug-Builds, aber NICHT mehr debuggable (öffentliches Repo: sonst liest jeder per adb run-as die Tokens).
        // Was bisher an BuildConfig.DEBUG hing, hängt an ENTWICKLUNG – Verhalten bleibt gleich.
        buildConfigField("boolean", "ENTWICKLUNG", "false")
        // 0.1.15: Schein-§0 für Screenshots (ScheinEinrichtung) – NICHT an ENTWICKLUNG koppeln, denn die Auto-Build
        // (debug) hat ENTWICKLUNG = true. Standard aus, nur per -PpanoptesScreenshotModus=true für Emulator-Abnahmen.
        buildConfigField("boolean", "SCREENSHOT_MODUS",
            if ((project.findProperty("panoptesScreenshotModus") as? String) == "true") "true" else "false")
        // 0.1.15.1: BootReceiver überlässt den Start nach MY_PACKAGE_REPLACED nur dann der IDE (Android Studio „Run“),
        // wenn ausdrücklich so gebaut (-PpanoptesIdeStart=true). Standard aus: Auto- und Community-Builds
        // (ENTWICKLUNG = true) starten nach einem In-App-Update selbst minimiert neu.
        buildConfigField("boolean", "IDE_START",
            if ((project.findProperty("panoptesIdeStart") as? String) == "true") "true" else "false")
        // Stationaerer Fahrerdisplay-Fail-safe-Test. Standardmaessig in JEDEM Build aus;
        // nur ein bewusst mit -PpanoptesPhysicalSafetyTestHooks=true gebauter,
        // signierter Testkandidat akzeptiert den kurzlebigen lokalen ADB-Marker.
        // Es gibt absichtlich keinen Web-, Intent- oder dauerhaften Config-Schalter.
        buildConfigField("boolean", "PHYSICAL_SAFETY_TEST_HOOKS",
            if ((project.findProperty("panoptesPhysicalSafetyTestHooks") as? String) == "true") "true" else "false")
    }

    buildFeatures {
        buildConfig = true
        aidl = true
    }

    // 0.1.43.49: nur die angebotenen Sprachen (res/xml/locales_config.xml) in resources.arsc, sonst liegen alle
    // rund 80 Sprachen von AndroidX/Material mit in der APK.
    androidResources { localeFilters += listOf("en", "de", "fr", "it", "nl", "es", "pt", "tr", "pl", "hu") }

    lint {
        // This stops the build from failing due to the old targetSdk 28
        checkReleaseBuilds = false
        disable += "ExpiredTargetSdkVersion"
        // 0.1.15 (Kern 8): Gate NewApi (Auto = Android 10/API 29; Vorfall 0.1.14 readAllBytes). lint.xml stuft alle
        // übrigen Prüfungen auf Warnung herab, damit nur NewApi den Lauf abbricht – Lint läuft weiter vollständig.
        // Noch NICHT Pflicht (Koordination 23.10.): lintDebug braucht > 6 GB Heap und sehr lange; scharf nur mit
        // `-PlintGate` (z. B. -Dorg.gradle.jvmargs=-Xmx12g). Pflicht-Gate bleibt bis 0.1.16 MinSdkApiTest.
        lintConfig = file("lint.xml")
        fatal += "NewApi"
        abortOnError = project.hasProperty("lintGate")
        // androidx-Lifecycle-Detektor stürzt in SettingsAboutFragment.kt ab (NPE) und bricht sonst den ganzen Lauf ab
        disable += "NullSafeMutableLiveData"
        // Gate gilt dem App-Code, nicht den androidTest-Quellen (deren Abhängigkeiten offline oft fehlen)
        ignoreTestSources = true
    }
    
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            // Enable minification and shrinking for release builds
            isMinifyEnabled = true
            isShrinkResources = true
            
            // Auto-detect if DaemonLogConfig has any logging flags enabled.
            // When ALL flags are false (production): include proguard-rules-strip-logs.pro
            //   → R8 strips all log calls from bytecode
            // When ANY flag is true (debug build): exclude proguard-rules-strip-logs.pro
            //   → log calls stay in bytecode, DaemonLogConfig controls which tags write to disk
            val logConfigFile = file("src/main/java/at/greenchili/surfmate/logging/DaemonLogConfig.java")
            val loggingEnabled = if (logConfigFile.exists()) {
                val content = logConfigFile.readText()
                val enableAllMatch = Regex("""public static final boolean ENABLE_ALL\s*=\s*true""").containsMatchIn(content)
                val anyFlagTrue = Regex("""public static final boolean (?!ANY_LOGGING_ENABLED)\w+\s*=\s*true""").containsMatchIn(content)
                enableAllMatch || anyFlagTrue
            } else false
            
            val proguardFilesList = mutableListOf(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                file("proguard-rules.pro")
            )
            if (loggingEnabled) {
                // Logging enabled: do NOT include strip-logs → log calls survive R8
                println("⚠ DaemonLogConfig: Logging ENABLED — DaemonLogger file logging kept, console still stripped")
            } else {
                // Production: include strip-logs → R8 removes all log calls
                proguardFilesList.add(file("proguard-rules-strip-logs.pro"))
            }
            // Console logging (android.util.Log, System.out/err) is ALWAYS stripped in
            // release builds, independent of the DaemonLogConfig file-logging flags above.
            // (loggingEnabled only governs DaemonLogger FILE logging via strip-logs.)
            // Optional: this ruleset is not part of the open-source tree, so only add it
            // when present. Without it the build still succeeds — console calls simply
            // survive R8 instead of being stripped.
            val stripConsole = file("proguard-rules-strip-console.pro")
            if (stripConsole.exists()) proguardFilesList.add(stripConsole)
            proguardFiles(*proguardFilesList.toTypedArray())
            
            signingConfig = signingConfigs.getByName("release")
            
            // SurfMate: kein fremder Update-Kanal (Updates kommen nur von uns)
            buildConfigField("String", "UPDATE_CHANNEL", "\"\"")
        }
        debug {
            isMinifyEnabled = false
            // 0.1.15: nicht debuggable (kein run-as, keine Debugger-Anbindung); BuildConfig.DEBUG wird dadurch false.
            isDebuggable = false
            buildConfigField("boolean", "ENTWICKLUNG", "true")
            signingConfig = signingConfigs.getByName("panoptes")

            // SurfMate: kein fremder Update-Kanal (Updates kommen nur von uns)
            buildConfigField("String", "UPDATE_CHANNEL", "\"\"")
        }
        // Diagnose: the rolling/bleeding-edge channel, shipped as a RELEASE build but
        // with diagnostics ON so diagnose customers can upload complete per-daemon
        // logs. initWith(release) inherits minify/shrink/signing; we reset proguardFiles
        // to the base rules WITHOUT the log-stripping file so logcat + DaemonLogger file
        // calls survive R8 regardless of DaemonLogConfig flags.
        create("diagnose") {
            initWith(getByName("release"))
            // initWith copies release's proguardFiles (which may include strip-logs).
            // Reset and re-add ONLY the base rules — WITHOUT strip-logs — so logging
            // survives R8 in diagnose. (proguard-rules.pro has no log-stripping rules.)
            setProguardFiles(emptyList<Any>())
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                file("proguard-rules.pro")
            )
            // Release signing carries over via initWith; set explicitly so a future
            // release-block change can't silently drop it.
            signingConfig = signingConfigs.getByName("release")
            // Rolling channel + diagnostics on.
            buildConfigField("String", "UPDATE_CHANNEL", "\"\"")
            buildConfigField("boolean", "LOG_CAPTURE", "true")
            // (LOG_UPLOAD_URL / Log-Upload zu einem Cloudflare Worker in 0.1.9 entfernt, Regel 2)
        }
    }
    
    // Split APKs by ABI - creates smaller APKs per architecture
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")  // Only arm64 for BYD
            isUniversalApk = false  // Don't create universal APK
        }
    }
    
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    sourceSets {
        getByName("main") {
            // Tell Gradle to pick up .so files from your custom download folder
            jniLibs.srcDirs("src/main/cpp/openh264/lib")
        }
    }
    kotlinOptions { jvmTarget = "11" }
    
    packaging {
        resources {
            excludes += listOf(
                "META-INF/LICENSE.md",
                "META-INF/LICENSE-notice.md",
                "META-INF/NOTICE.md",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/DEPENDENCIES",
                "META-INF/INDEX.LIST",
                "META-INF/*.kotlin_module"
            )
            // Both paho.mqttv3 and paho.mqttv5 jars ship the same i18n
            // bundle.properties — pick first to silence the merge conflict.
            // The file is OSGi metadata, never read at runtime in our setup.
            pickFirsts += listOf(
                "bundle.properties"
            )
        }
        // Exclude unnecessary native libs from dependencies
        jniLibs {
            // CRITICAL: Compresses .so files in the APK (saves ~20MB+)
            useLegacyPackaging = true

            // libtailscale.so is a UPX-packed Android executable intentionally
            // disguised as a JNI library so PackageManager extracts it. Running
            // llvm-strip after UPX rewrites the tested payload and removes UPX's
            // integrity metadata, so package this one file byte-for-byte.
            keepDebugSymbols += "**/libtailscale.so"
            // libwireguard.so (wgproxy) is UPX-packed the same way
            keepDebugSymbols += "**/libwireguard.so"

            // Keep only arm64-v8a (You already have this, but good to keep)
            excludes += listOf(
                "lib/armeabi-v7a/**",
                "lib/x86/**",
                "lib/x86_64/**"
            )
        }
    }
}

/*
 * BYD SDK Stubs Architecture:
 * 
 * The classes in android.hardware.bydauto.* are compile-time stubs that allow
 * the code to compile without the actual BYD SDK JAR.
 * 
 * At runtime on BYD devices:
 * - The real BYD SDK classes are loaded by the boot classloader (higher priority)
 * - Our managers (RadarManager, BodyworkManager) use REFLECTION to get instances
 * - Class.forName() returns the real class from the system framework, not our stub
 * - The stubs in our APK are never actually instantiated
 * 
 * This works because:
 * 1. Boot classloader classes take precedence over app classes
 * 2. We use reflection: Class.forName("android.hardware.bydauto.radar.BYDAutoRadarDevice")
 * 3. getInstance() is called via reflection on the real class
 */

// ── DiLink BYD Auto compile stubs (built from SOURCE, not bundled into APK) ──────────
val bydautoStubsClasses = layout.buildDirectory.dir("bydauto-stubs/classes")
val compileBydautoStubs = tasks.register<JavaCompile>("compileBydautoStubs") {
    source(fileTree(rootProject.file("stubs-bydauto")) { include("android/**/*.java") })
    classpath = files(android.bootClasspath)
    options.release.set(17)
    destinationDirectory.set(bydautoStubsClasses)
}
val bydautoStubsJar = tasks.register<Jar>("bydautoStubsJar") {
    dependsOn(compileBydautoStubs)
    from(bydautoStubsClasses)
    archiveFileName.set("bydauto-stubs.jar")
    destinationDirectory.set(layout.buildDirectory.dir("bydauto-stubs"))
}

dependencies {
    // OEM NaviInfo payload for the BYD AutoContainer turn-by-turn channel.
    // Apache-2.0; see THIRD_PARTY_NOTICES.md.
    implementation("com.google.flatbuffers:flatbuffers-java:1.12.0")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    
    // Navigation
    implementation(libs.androidx.navigation.fragment.ktx)
    implementation(libs.androidx.navigation.ui.ktx)
    
    // Lifecycle & ViewModel
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.livedata.ktx)

    // Onboarding overlay motion. Both were transitive-only (pulled by
    // navigation-fragment + material); declared explicitly so a transitive
    // bump can't drop the edge the onboarding guide depends on.
    //   - dynamicanimation: SpringAnimation for the tip-card settle + wizard
    //     success scale-in (Choreographer-driven, no GL — cheap on Adreno 610).
    //   - transition: AutoTransition / MaterialFadeThrough for stepper + card
    //     content swaps (already used by SettingsFragment, was transitive).
    implementation(libs.androidx.dynamicanimation)
    implementation(libs.androidx.transition)
    
    // QR Code generation
    implementation(libs.zxing.core)

    // MapLibre Native Android — GPU-accelerated vector map renderer (BSD, no key).
    // RoadSense map view: route search + hazard-icon plotting over OpenFreeMap tiles.
    // Pinned to the conservative 11.x line (minSdk 21 << our 28); ships an arm64-v8a
    // .so that rides the existing arm64-only split + useLegacyPackaging path.
    implementation(libs.maplibre.android.sdk)

    // NOTE: ferrostar:core was evaluated for turn-by-turn guidance and REJECTED —
    // 0.51.0 is compiled with Kotlin 2.3.0 (+ drags kotlin-stdlib 2.3.20, newer
    // okhttp/okio) which is incompatible with this project's Kotlin 2.0.21, and it
    // also requires core-library desugaring + a JNA/Rust .so per ABI. Bumping the
    // app-wide Kotlin toolchain for one feature is an unacceptable regression risk.
    // Instead the guidance state machine (Valhalla route parse, off-route detection,
    // step advancement, ETA) is implemented natively in at.greenchili.surfmate.navmap.nav
    // against the Valhalla JSON — no heavy native dep, no toolchain change.
    
    // ADB client for daemon launching
    // 0.1.43.46: dadb zieht sonst JUnit (GraalVM-Testhilfe) mit in die APK
    implementation(libs.dadb) { exclude(group = "org.graalvm.buildtools") }
    
    // WebSocket server for zero-latency H.264 streaming
    implementation("org.java-websocket:Java-WebSocket:1.5.4")
    

    
    implementation(libs.androidx.work.runtime.ktx)
    
    // TensorFlow Lite for AI inference. CPU-only (XNNPACK) — GPU delegate
    // intentionally removed: on Adreno 610 (unified-memory SoC) concurrent
    // OpenCL inference and the H.265 hardware encoder share one DDR bus,
    // producing 200–300 ms eglSwapBuffers stalls during recording. CPU
    // inference is the only physical bypass for the bandwidth contention.
    // See YoloDetector.kt for the full mechanism comment.
    // Upstream #1473: LiteRT 1.x is the same runtime under its new coordinates (package
    // org.tensorflow.lite unchanged, also for the OCR in parking/signage). From this line on,
    // XNNPACK also runs convolutions with INT8 weights and float activations, which is what
    // the shipped yolo26n is made of (DiLink 3.0: 93-98 % instead of 182-190 % of one core).
    implementation("com.google.ai.edge.litert:litert:1.4.2")
    implementation("com.google.ai.edge.litert:litert-support:1.4.2")
    
    // OkHttp for Telegram HTTP client with proxy support (0.1.43.23, upstream #1515: 4.12.1, Zertifikats-Sperrliste)
    implementation("com.squareup.okhttp3:okhttp:4.12.1")
    
    // 0.1.20 Panoptes-Brücke (Noise): X25519 + ChaCha20-Poly1305 aus Tink
    implementation("com.google.crypto.tink:tink-android:1.8.0")
    
    // H2 Database - Pure Java embedded SQL (no native dependencies, no .so files)
    // Works for UID 2000 because it's 100% Java bytecode - no Android framework needed
    implementation("com.h2database:h2:2.2.224")

    // Eclipse Paho MQTT - Pure Java MQTT client (no native dependencies)
    // mqttv3 used by HA/Mosquitto publish path (MqttPublisherService).
    // mqttv5 used by BydCloudMqttSubscriber — BYD's EMQ broker only pushes
    // vehicleInfo events to MQTT v5 subscribers; v3.1.1 connects fine but
    // gets zero messages.  The two lib jars use different packages so they
    // coexist cleanly.
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
    implementation("org.eclipse.paho:org.eclipse.paho.mqttv5.client:1.2.5")

    // Weckwort-Messung Stufe 1 (Schalter sprache.weckwortMessung, Standard AUS): lokale Spracherkennung Vosk
    // (Apache-2.0, Maven Central). Nur arm64 landet im APK (packaging.jniLibs.excludes). Das Sprachmodell ist NICHT
    // im APK, es liegt nur zum Messen im App-Ordner (weckwort/modell). JNA wird unter Apache-2.0 genutzt
    // (doppelt lizenziert LGPL-2.1-or-later / Apache-2.0). Kein Audio verlässt das Gerät, nichts wird gespeichert.
    implementation("com.alphacephei:vosk-android:0.3.47")
    implementation("net.java.dev.jna:jna:5.13.0@aar")

    testImplementation(libs.junit)
    // Android's mockable org.json stubs throw in local JVM tests.
    testImplementation("org.json:json:20231013")
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)

    // Compile against BYD Auto stubs without bundling dummy mocks into APK classes.dex
    compileOnly(files(bydautoStubsJar.flatMap { it.archiveFile }))
    testImplementation(files(bydautoStubsJar.flatMap { it.archiveFile }))
}

