import com.android.build.api.artifact.SingleArtifact
import groovy.json.JsonOutput
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}

val buildFleetwing by tasks.registering(Exec::class) {
    inputs.files(rootProject.fileTree("fleetwing") { exclude("target/**") },
        rootProject.fileTree("third-party/webrtc/include"), rootProject.file("third-party/webrtc/android.json"),
        rootProject.file("scripts/build-fleetwing.sh"), rootProject.file("scripts/fleetwing-licences.py"))
    outputs.dir(layout.buildDirectory.dir("fleetwing/assets"))
    outputs.dir(layout.buildDirectory.dir("fleetwing/jniLibs"))
    commandLine("bash", rootProject.file("scripts/build-fleetwing.sh"))
}

val webrtcArchive = layout.buildDirectory.file("webrtc/kithmoot-webrtc.aar")
val verifyWebrtcPrepared by tasks.registering(Exec::class) {
    inputs.files(webrtcArchive, rootProject.file("third-party/webrtc/android.json"),
        rootProject.file("scripts/prepare-webrtc-android.py"))
    commandLine("python3", rootProject.file("scripts/prepare-webrtc-android.py"), "--verify-prepared")
}

val linkBridgeDirectory = layout.buildDirectory.dir("link-bridge")
val requiredLinkBridgeFiles = listOf(
    "jniLibs/arm64-v8a/liblink_ffi.so",
    "jniLibs/x86_64/liblink_ffi.so",
    "kotlin/dev/forgesworn/link/ffi/link_ffi.kt",
    "manifest.json",
)
val verifyLinkBridgePrepared by tasks.registering {
    inputs.files(requiredLinkBridgeFiles.map { relative -> linkBridgeDirectory.map { it.file(relative) } })
    inputs.file(rootProject.file("scripts/prepare-link-bridge.py"))
    doLast {
        val root = linkBridgeDirectory.get().asFile
        val missing = requiredLinkBridgeFiles.filter { !root.resolve(it).isFile || root.resolve(it).length() == 0L }
        require(missing.isEmpty()) {
            "ForgeSworn Link bridge is not prepared; missing: ${missing.joinToString()}. " +
                "Run scripts/fetch-link-bridge.sh and scripts/prepare-link-bridge.py first."
        }
        val verification = providers.exec {
            commandLine("python3", rootProject.file("scripts/prepare-link-bridge.py"), "--verify-prepared")
        }
        check(verification.result.get().exitValue == 0) {
            verification.standardError.asText.get().trim()
        }
    }
}

// Product selection is independent of the debug-only development switches.
val invitationProfile = providers.gradleProperty("kithmoot.invitationProfile").orNull ?: "admin2"
require(invitationProfile in setOf("disabled", "admin2")) {
    "kithmoot.invitationProfile must be disabled or admin2"
}
val accountNetworkDefault = providers.gradleProperty("kithmoot.accountNetworkDefault").orNull ?: "nostr"
require(accountNetworkDefault in setOf("nostr", "private-invitations")) {
    "kithmoot.accountNetworkDefault must be nostr or private-invitations"
}
fun explicitBoolean(name: String): Boolean {
    val value = providers.gradleProperty(name).orNull ?: "false"
    require(value in setOf("true", "false")) { "$name must be true or false" }
    return value == "true"
}
val adminInvitationBundle = explicitBoolean("kithmoot.adminInvitationBundle")
val invitationPreview = explicitBoolean("kithmoot.experimentalInvitationMls")
val callProbe = explicitBoolean("kithmoot.callProbe")
val labMetadataObserver = explicitBoolean("kithmoot.labMetadataObserver")
// New timed rooms ask a node that offers it to forward their calls.
val forwardedCalls = explicitBoolean("kithmoot.forwardedCalls")
if (labMetadataObserver) gradle.taskGraph.whenReady {
    require(allTasks.none { it.project == project && it.name.contains("Release", ignoreCase = true) }) {
        "Lab metadata observer cannot build release tasks."
    }
}
require(invitationProfile != "admin2" || (!adminInvitationBundle && !invitationPreview)) {
    "Admin2 product profile excludes both local development switches."
}
if (adminInvitationBundle) {
    require(invitationPreview) { "Admin2 bundle requires explicit experimental invitation development opt-in." }
    gradle.taskGraph.whenReady {
        require(allTasks.none { it.project == project && it.name.contains("Release", ignoreCase = true) }) { "Local Admin2 development bundle cannot build release tasks." }
    }
}
// Legacy builds exist only to reproduce upgrades in debug fixtures.
if (invitationProfile == "disabled") gradle.taskGraph.whenReady {
    require(allTasks.none { it.project == project && it.name.contains("Release", ignoreCase = true) }) {
        "Private groups are required in release builds."
    }
}
// This trial keeps the reviewed bundle and its Kotlin binding mandatory.
// The only replacements are two pinned debug libraries, only for the lab or
// a separately installed test app. Neither can produce a release.
val trialOpenMls = explicitBoolean("kithmoot.trialOpenMls")
val mlsTestBuild = explicitBoolean("kithmoot.mlsTestBuild")
require(!mlsTestBuild || (trialOpenMls && !labMetadataObserver && !callProbe)) {
    "MLS tester requires the trial libraries and excludes lab observation and call probes."
}
if (mlsTestBuild) gradle.taskGraph.whenReady {
    require(allTasks.none { it.project == project && it.name.contains("Release", ignoreCase = true) }) {
        "MLS tester cannot build release tasks."
    }
}
require(!trialOpenMls || ((labMetadataObserver || mlsTestBuild) && invitationProfile == "admin2")) {
    "OpenMLS trial requires the Admin2 lab or tester debug profile."
}
require(!(trialOpenMls || labMetadataObserver) || invitationProfile != "admin2" || accountNetworkDefault == "private-invitations") {
    "Admin2 lab and trial builds require private-invitations."
}
val trialLibraries = layout.buildDirectory.dir("openmls-trial/jniLibs")
val verifyTrialLibraries by tasks.registering(Exec::class) {
    inputs.dir(trialLibraries)
    inputs.file(rootProject.file("scripts/verify-openmls-trial.py"))
    inputs.file(layout.buildDirectory.file("vmls-ffi/kotlin/dev/forgesworn/vmls/ffi/vmls_ffi.kt"))
    commandLine("python3", rootProject.file("scripts/verify-openmls-trial.py"))
}

// Product builds include the pinned Admin2 engine. The device setting controls activation.
// Debug trials still use the original binding and their own debug-only JNI.
val admin2ProductBundle = invitationProfile == "admin2" && !trialOpenMls
val vmlsFfiDirectory = layout.buildDirectory.dir(when {
    admin2ProductBundle -> "vmls-admin2-ffi"
    adminInvitationBundle -> "vmls-admin-ffi"
    else -> "vmls-ffi"
})
val requiredVmlsFfiFiles = listOf(
    "jniLibs/arm64-v8a/libvmls_ffi.so",
    "jniLibs/x86_64/libvmls_ffi.so",
    "kotlin/dev/forgesworn/vmls/ffi/vmls_ffi.kt",
    "manifest.json",
    "manifest.txt",
)
val verifyVmlsFfiPrepared by tasks.registering {
    inputs.property("adminInvitationBundle", adminInvitationBundle)
    inputs.property("admin2ProductBundle", admin2ProductBundle)
    inputs.file(rootProject.file("scripts/prepare-vmls-ffi.py"))
    inputs.file(rootProject.file("scripts/prepare-admin-vmls-dev.py"))
    inputs.files(requiredVmlsFfiFiles.map { relative -> vmlsFfiDirectory.map { it.file(relative) } })
    doLast {
        val root = vmlsFfiDirectory.get().asFile
        val missing = requiredVmlsFfiFiles.filter { !root.resolve(it).isFile || root.resolve(it).length() == 0L }
        require(missing.isEmpty()) {
            val prepare = when {
                admin2ProductBundle -> "python3 scripts/prepare-vmls-ffi.py --admin2 ARCHIVE"
                adminInvitationBundle -> "python3 scripts/prepare-admin-vmls-dev.py"
                else -> "scripts/fetch-vmls-ffi.sh and scripts/prepare-vmls-ffi.py"
            }
            "The VMLS engine bundle is not prepared; missing: ${missing.joinToString()}. Run $prepare first."
        }
        val verification = providers.exec {
            val script = if (adminInvitationBundle) "scripts/prepare-admin-vmls-dev.py" else "scripts/prepare-vmls-ffi.py"
            commandLine("python3", rootProject.file(script))
            if (admin2ProductBundle) args("--admin2")
            args("--verify-prepared")
        }
        check(verification.result.get().exitValue == 0) { verification.standardError.asText.get().trim() }
    }
}

// The built-in call relay's library (spry-turn's libspry_relay.so, stage A3),
// unpacked into build/spry-relay after its archive, provenance and every file
// hash are verified. Bundled in every build; nothing starts it until A4.
val spryRelayDirectory = layout.buildDirectory.dir("spry-relay")
val requiredSpryRelayFiles = listOf(
    "jniLibs/arm64-v8a/libspry_relay.so",
    "jniLibs/x86_64/libspry_relay.so",
    "provenance.json",
    "notices/spry/LICENSE",
    "notices/spry/NOTICE",
    "notices/spry/THIRD_PARTY_LICENSES.txt",
)
val verifySpryRelayPrepared by tasks.registering {
    inputs.file(rootProject.file("scripts/prepare-spry-relay.py"))
    inputs.files(requiredSpryRelayFiles.map { relative -> spryRelayDirectory.map { it.file(relative) } })
    doLast {
        val root = spryRelayDirectory.get().asFile
        val missing = requiredSpryRelayFiles.filter { !root.resolve(it).isFile || root.resolve(it).length() == 0L }
        require(missing.isEmpty()) {
            "The built-in relay library is not prepared; missing: ${missing.joinToString()}. " +
                "Run scripts/fetch-spry-relay.sh and scripts/prepare-spry-relay.py first."
        }
        val verification = providers.exec {
            commandLine("python3", rootProject.file("scripts/prepare-spry-relay.py"), "--verify-prepared")
        }
        check(verification.result.get().exitValue == 0) { verification.standardError.asText.get().trim() }
    }
}

android {
    namespace = "dev.forgesworn.kithmoot"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.forgesworn.kithmoot"
        manifestPlaceholders["appLabel"] = "@string/app_name"
        // The first production APK rotates away from the published preview
        // certificate. Android 13 is the floor on which the selected v3
        // lineage semantics are consistent and testable.
        minSdk = 33
        targetSdk = 35
        // Remain newer than the 0.6.3 rendezvous candidate (code 26).
        versionCode = 299
        versionName = "0.6.276"

        buildConfigField("String", "ACCOUNT_NETWORK_DEFAULT", "\"$accountNetworkDefault\"")
        buildConfigField("String", "INVITATION_PROFILE", "\"$invitationProfile\"")
        buildConfigField("boolean", "EXPERIMENTAL_INVITATION_MLS", "false")
        buildConfigField("boolean", "LAB_METADATA_OBSERVER", "false")
        buildConfigField("boolean", "FORWARDED_CALLS", "false")
        buildConfigField("boolean", "EXPERIMENTAL_ADMIN_INVITATION_MLS", "false")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // The STUN servers a call asks when the person has set none of their
        // own: Google's, then Cloudflare's public servers (1 November 2026; they
        // were Cloudflare's alone from 23 October 2026). A build
        // can name others, comma-separated, with -Pkithmoot.defaultStun=...,
        // or none with an empty value.
        val defaultStun = providers.gradleProperty("kithmoot.defaultStun").orNull ?: "stun:stun.l.google.com:19302,stun:stun.cloudflare.com:3478"
        require(defaultStun.matches(Regex("^[A-Za-z0-9:.,\\[\\]-]*$"))) { "kithmoot.defaultStun: use stun:host:port, separated by commas" }
        buildConfigField("String", "DEFAULT_STUN_URLS", "\"$defaultStun\"")

        ndk {
            // The native libraries are the bulk of the APK. arm64 is every
            // phone that can run Android 13; x86_64 is only for emulators, so
            // release builds drop it (see androidComponents below).
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    // Bundle just this APK's entry. An update offer may be newer or unavailable.
    val releaseHistory = providers.fileContents(rootProject.layout.projectDirectory.file("docs/android-release.md"))
        .asText.get().lines()
    val heading = "## ${defaultConfig.versionName} (${defaultConfig.versionCode}) — "
    val start = releaseHistory.indices.singleOrNull { releaseHistory[it].startsWith(heading) }
        ?: error("Expected exactly one '$heading' entry in docs/android-release.md")
    val title = releaseHistory[start].removePrefix(heading).trim()
    val summary = releaseHistory.drop(start + 1).takeWhile { !it.startsWith("#") }
        .joinToString("\n").trim().replace(Regex("(?<!\n)\n(?!\n)"), " ").replace("**", "")
    require(title.isNotEmpty() && summary.isNotEmpty()) { "Missing title or summary for $heading" }
    defaultConfig.buildConfigField("String", "INSTALLED_RELEASE_TITLE", JsonOutput.toJson(title))
    defaultConfig.buildConfigField("String", "INSTALLED_RELEASE_SUMMARY", JsonOutput.toJson(summary))

    buildTypes {
        debug {
            if (mlsTestBuild) {
                applicationIdSuffix = ".mlstest"
                manifestPlaceholders["appLabel"] = "KithMoot MLS"
            }
            if (callProbe) applicationIdSuffix = ".callprobe"
            // Explicit local opt-in; release always retains default false.
            buildConfigField("boolean", "EXPERIMENTAL_INVITATION_MLS", invitationPreview.toString())
            buildConfigField("boolean", "LAB_METADATA_OBSERVER", labMetadataObserver.toString())
            buildConfigField("boolean", "FORWARDED_CALLS", forwardedCalls.toString())
            buildConfigField("boolean", "EXPERIMENTAL_ADMIN_INVITATION_MLS", (invitationPreview && adminInvitationBundle).toString())
        }
        release {
            // Gradle always produces an unsigned release. The release script
            // applies the owner-selected key and reviewed certificate lineage
            // with explicit APK Signature Scheme v3 settings.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = false
            isReturnDefaultValues = true
        }
    }

    // Only the separate debug probe can resolve the reserved test hostname
    // to the emulator host. Release and ordinary debug use the signed URL.
    sourceSets.getByName("debug").java.srcDir(if (callProbe) "src/callProbe/rtp" else "src/standard/rtp")
    sourceSets.getByName("release").java.srcDir("src/standard/rtp")
    if (callProbe) sourceSets.getByName("androidTest").manifest.srcFile("src/callProbe/AndroidManifest.xml")
    sourceSets.getByName("androidTest").assets.srcDir("../protocol/src/test/resources")
    sourceSets.getByName("androidTest").assets.srcDir("src/test/resources/attachments")
    sourceSets.getByName("androidTest").assets.srcDir(layout.buildDirectory.dir("browser-call-interop"))
    // The reviewed Link bundle is unpacked into build/link-bridge only after
    // its archive and per-file manifest have been verified. Never copy these
    // generated bindings or JNI libraries into source control.
    sourceSets.getByName("main").java.srcDir(layout.buildDirectory.dir("link-bridge/kotlin"))
    sourceSets.getByName("main").jniLibs.srcDir(layout.buildDirectory.dir("link-bridge/jniLibs"))
    // The reviewed VMLS engine bundle (vennel's vmls-ffi, P3-03b), unpacked
    // the same way into the selected bundle directory after its archive and manifest are
    // verified. Every build carries it (shipped after vennel's D1 review), and
    // CI checks that the release APK has the library, for arm64 only.
    sourceSets.getByName("main").java.srcDir(vmlsFfiDirectory.map { it.dir("kotlin") })
    if (trialOpenMls) {
        sourceSets.getByName("debug").jniLibs.srcDir(trialLibraries)
    } else {
        sourceSets.getByName("main").jniLibs.srcDir(vmlsFfiDirectory.map { it.dir("jniLibs") })
    }
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("fleetwing/assets"))
    sourceSets.getByName("main").jniLibs.srcDir(layout.buildDirectory.dir("fleetwing/jniLibs"))
    sourceSets.getByName("main").jniLibs.srcDir(spryRelayDirectory.map { it.dir("jniLibs") })
    // Spry's licence, notice and third-party licences, as assets/spry/.
    sourceSets.getByName("main").assets.srcDir(spryRelayDirectory.map { it.dir("notices") })

    packaging {
        // Compress dex and native libraries inside the APK. With minSdk 33 AGP
        // stores both uncompressed, which suits Play (it compresses the
        // download) but not a sideloaded or Zapstore APK, where the file is
        // the download: 0.6.60 was 142 MB, almost all of it dex and native
        // code stored raw.
        dex { useLegacyPackaging = true }
        jniLibs { useLegacyPackaging = true }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // BouncyCastle ships signature files that collide once the jar is
            // merged into the APK.
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }

    // AGP embeds an encrypted Play Store dependency block in the APK signing
    // block by default. Only Google can read it, and it has no business in a
    // binary meant to be reproducible by whoever builds it.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

val verifyAttachmentCleaner by tasks.registering(Exec::class) {
    inputs.files(rootProject.file("scripts/check-attachment-cleaner.py"),
        rootProject.file("scripts/attachment-cleaner/bridge.ts"),
        file("src/main/assets/attachment-cleaner/cleaner.js"),
        file("src/main/assets/attachment-cleaner/provenance.json"),
        file("src/main/assets/attachment-cleaner/THIRD-PARTY-NOTICES.txt"))
    commandLine("python3", rootProject.file("scripts/check-attachment-cleaner.py"))
}

val verifyRoomBoard by tasks.registering(Exec::class) {
    inputs.files(rootProject.file("scripts/check-room-board.py"),
        rootProject.file("scripts/room-board/bridge.ts"))
    inputs.dir(file("src/main/assets/room-board"))
    commandLine("python3", rootProject.file("scripts/check-room-board.py"))
}

tasks.named("preBuild") {
    dependsOn(verifyAttachmentCleaner)
    dependsOn(verifyRoomBoard)
    dependsOn(verifyLinkBridgePrepared)
    dependsOn(verifySpryRelayPrepared)
    dependsOn(verifyWebrtcPrepared, buildFleetwing)
}

// Every build needs the VMLS engine bundle, release as well as debug.
tasks.matching { it.name == "preDebugBuild" || it.name == "preReleaseBuild" }.configureEach {
    dependsOn(verifyVmlsFfiPrepared)
    if (trialOpenMls) dependsOn(verifyTrialLibraries)
}

// Bundled MediaPipe camera inference uses local no-op datatransport classes. Reject the real telemetry runtime and unreviewed
// MediaPipe versions so a dependency upgrade cannot silently restore reporting.
abstract class VerifyNoDatatransportTelemetryTask : DefaultTask() {
    @get:Internal
    abstract val rootComponent: Property<org.gradle.api.artifacts.result.ResolvedComponentResult>

    @get:InputFile
    abstract val mergedManifest: RegularFileProperty

    @get:InputFile
    abstract val bundledModel: RegularFileProperty

    @TaskAction
    fun verify() {
        val offending = mutableSetOf<String>()
        val cameraSdks = mutableSetOf<String>()
        val googleLibraries = mutableSetOf<String>()
        // Play services, Firebase and ML Kit put Google Play services code in the
        // APK, which stores such as Zapstore flag as "Google services". QR codes
        // use the vendored ForgeSworn QR library instead (docs/third-party/forgesworn-qr.md).
        val forbiddenGoogleGroups = listOf(
            "com.google.android.gms",
            "com.google.firebase",
            "com.google.mlkit",
            "com.google.zxing",
        )
        val visited = mutableSetOf<org.gradle.api.artifacts.component.ComponentIdentifier>()

        fun visit(component: org.gradle.api.artifacts.result.ResolvedComponentResult) {
            if (!visited.add(component.id)) return
            if (component.moduleVersion?.group == "com.google.android.datatransport") {
                offending += component.moduleVersion.toString()
            }
            val group = component.moduleVersion?.group
            if (group != null && forbiddenGoogleGroups.any { group == it || group.startsWith("$it.") }) {
                googleLibraries += component.moduleVersion.toString()
            }
            if (component.moduleVersion?.group == "com.google.mediapipe") {
                cameraSdks += component.moduleVersion.toString()
            }
            for (dep in component.dependencies.filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>()) {
                visit(dep.selected)
            }
        }
        visit(rootComponent.get())

        val approvedCameraSdks = setOf(
            "com.google.mediapipe:tasks-vision:0.10.35",
            "com.google.mediapipe:tasks-core:0.10.35",
        )
        require(cameraSdks == approvedCameraSdks) {
            "Camera SDKs differ from the reviewed telemetry-free dependency pins: $cameraSdks. " +
                "Review the logging path before changing these pins (docs/effects-no-telemetry.md)."
        }
        val model = bundledModel.get().asFile.readBytes()
        val modelSha256 = MessageDigest.getInstance("SHA-256").digest(model).joinToString("") { "%02x".format(it) }
        require(model.size == 249_537 && modelSha256 == "191ac9529ae506ee0beefa6b2c945a172dab9d07d1e802a290a4e4038226658b") {
            "The bundled camera model differs from its reviewed pin (assets/models/README.md)."
        }

        require(googleLibraries.isEmpty()) {
            "Google Play services, Firebase, ML Kit or ZXing is back on the release " +
                "classpath ($googleLibraries). The APK must carry no Google services code; " +
                "QR codes use the vendored ForgeSworn QR library in dev.forgesworn.qr " +
                "(docs/third-party/forgesworn-qr.md)."
        }

        require(offending.isEmpty()) {
            "Google's datatransport telemetry runtime is back on the release " +
                "classpath ($offending). MediaPipe's tasks-core uses this to " +
                "report usage to Google, which this app " +
                "must never do silently. Restore the " +
                "`exclude(group = \"com.google.android.datatransport\")` on whichever " +
                "dependency reintroduced it in app/build.gradle.kts, or update " +
                "docs/effects-no-telemetry.md if the upstream fix has changed."
        }

        val manifestText = mergedManifest.get().asFile.readText()
        val forbiddenComponents = listOf(
            "TransportBackendDiscovery",
            "JobInfoSchedulerService",
            "AlarmManagerSchedulerBroadcastReceiver",
        )
        val present = forbiddenComponents.filter { manifestText.contains(it) }
        require(present.isEmpty()) {
            "The merged release manifest declares Google datatransport " +
                "component(s) $present, meaning something on the release classpath is using " +
                "the real telemetry runtime again even though no datatransport artifact " +
                "showed up on the dependency graph. See docs/effects-no-telemetry.md."
        }
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        // Only emulators and Intel Chromebooks run x86_64 Android, and
        // Chromebook users have the web app, so the release APK carries arm64
        // only and saves ~43 MB. CI's signing
        // lineage check installs the release APK on an x86_64 emulator and
        // passes -Pkithmoot.releaseEmulatorAbi=true to keep it.
        if (providers.gradleProperty("kithmoot.releaseEmulatorAbi").orNull != "true") {
            variant.packaging.jniLibs.excludes.add("lib/x86_64/**")
        }
        val verifyNoDatatransportTelemetry = tasks.register<VerifyNoDatatransportTelemetryTask>(
            "verifyNoDatatransportTelemetry",
        ) {
            group = "verification"
            description = "Fails if Google's datatransport telemetry runtime (used by " +
                "MediaPipe for usage reporting), Play services, Firebase or ML Kit is " +
                "back on the release build (docs/effects-no-telemetry.md)."
            rootComponent.set(
                configurations.named("${variant.name}RuntimeClasspath")
                    .map { it.incoming.resolutionResult.root },
            )
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            bundledModel.set(layout.projectDirectory.file("src/main/assets/models/selfie_segmenter.tflite"))
        }
        tasks.named("check") { dependsOn(verifyNoDatatransportTelemetry) }
        tasks.matching { it.name in setOf("packageRelease", "assembleRelease", "bundleRelease") }.configureEach {
            dependsOn(verifyNoDatatransportTelemetry)
        }
    }
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":protocol"))
    implementation(project(":sdk-signet-contacts"))
    implementation(project(":mesh-radio"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(files(webrtcArchive).builtBy(verifyWebrtcPrepared))
    implementation(libs.bouncycastle.provider)

    // QR-first sign-in and Bothy pairing decode on the device with the
    // ForgeSworn QR library, vendored under dev.forgesworn.qr
    // (docs/third-party/forgesworn-qr.md). CameraX supplies the lifecycle-safe preview.
    // No Google Play services, Firebase or ML Kit library may return: the
    // verifyNoDatatransportTelemetry guard fails the release build if one does.
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.media3.muxer)
    // Bundled selfie model: on-device inference, without a Play service or
    // runtime model download. MediaPipe's tasks-core depends on
    // com.google.android.datatransport for usage telemetry; it is excluded and
    // this app's no-op com/google/android/datatransport stand-ins take its
    // place. See docs/effects-no-telemetry.md.
    implementation(libs.mediapipe.tasks.vision) {
        exclude(group = "com.google.android.datatransport")
    }

    // UniFFI's generated Link and VMLS Kotlin bindings load their libraries
    // through JNA. Use the handset tester's aligned dispatcher for Admin2.
    val jnaVersion = if (admin2ProductBundle || mlsTestBuild) "5.19.1" else "5.14.0"
    implementation("net.java.dev.jna:jna:$jnaVersion@aar")

    // libsecp256k1: the JNI natives for the device, and the desktop natives so
    // the unit tests can sign and verify on a plain JVM.
    implementation(libs.secp256k1.jni.android)
    testRuntimeOnly(libs.secp256k1.jni.jvm)

    testImplementation(libs.junit)
    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}

// Read the exact shared interoperability fixture, without a second copy.
tasks.withType<Test>().configureEach {
    systemProperty("kithmoot.boxVectors", rootProject.file("protocol/src/test/resources/box-discovery.json").absolutePath)
    systemProperty("kithmoot.storageVectors", rootProject.file("protocol/src/test/resources/storage-vectors.json").absolutePath)
}
