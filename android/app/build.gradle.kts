import com.android.tools.profgen.ArtProfile
import com.android.tools.profgen.ArtProfileSerializer
import com.android.tools.profgen.MetadataVersion

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("androidx.baselineprofile")
}

// One version for all apps.
val version = Regex(""""version": "(\d+)\.(\d+)\.(\d+)"""").find(providers.fileContents(rootProject.layout.projectDirectory.file("../web/package.json")).asText.get())!!
val (major, minor, patch) = version.destructured

android {
    namespace = "io.github.riki137.notegram"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "io.github.riki137.notegram"
        minSdk = 29
        targetSdk = 36
        versionCode = major.toInt() * 10000 + minor.toInt() * 100 + patch.toInt()
        versionName = "$major.$minor.$patch"
    }
    signingConfigs {
        // The release key comes from the environment (GitHub secrets). Without it, the build is signed for testing only.
        System.getenv("NOTEGRAM_KEYSTORE")?.let { path ->
            create("release") {
                storeFile = file(path)
                storePassword = System.getenv("NOTEGRAM_KEYSTORE_PASSWORD")
                keyAlias = "notegram"
                keyPassword = System.getenv("NOTEGRAM_KEYSTORE_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    buildFeatures { compose = true }
    // Tables for ciphers that are not used here.
    packaging { resources.excludes += "org/bouncycastle/**" }
    dependenciesInfo { includeInApk = false }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.work:work-runtime:2.12.0")
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-ui:1.11.2")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.2")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-gif:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
    implementation("me.saket.telephoto:zoomable-image-coil3:0.19.0")
    implementation("io.nayuki:qrcodegen:1.8.0")
    testImplementation("junit:junit:4.13.2")
    baselineProfile(project(":baselineprofile"))
}

/**
 * Android 15 and newer compile an app while installing it when its profile is at assets/art-profile/baseline.prof.
 * The Android plugin only writes it for the Play Store and ProfileInstaller, which leaves a downloaded APK slow until
 * the phone optimizes apps overnight. This is the same profile in the format the installer reads.
 */
abstract class InstallProfile : DefaultTask() {
    @get:InputFiles
    abstract val compiled: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @TaskAction
    fun convert() {
        fun read(name: String) = ArtProfile(compiled.asFileTree.single { it.name == name })!!
        val out = assets.file("art-profile/baseline.prof").get().asFile.apply { parentFile.mkdirs() }
        out.outputStream().use { read("baseline.prof").addMetadata(read("baseline.profm"), MetadataVersion.V_002).save(it, ArtProfileSerializer.V0_1_5_S) }
    }
}

androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    val task = tasks.register<InstallProfile>("installProfile") { compiled.from(tasks.named { it == "compileReleaseArtProfile" }) }
    variant.sources.assets!!.addGeneratedSourceDirectory(task, InstallProfile::assets)
}
