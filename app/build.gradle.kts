import com.android.build.api.artifact.SingleArtifact
import java.util.Properties
import kotlinx.kover.gradle.plugin.dsl.AggregationType
import kotlinx.kover.gradle.plugin.dsl.CoverageUnit
import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kover)
}
val releaseVersion = rootProject.file("VERSION").readText().trim()
val versionParts = releaseVersion.split('.').map(String::toInt)
require(versionParts.size == 3 && versionParts.all { it in 0..999 })

/** Puts the texts of the licences into the assets of the app, under licenses/. */
abstract class CopyNotices : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val notices:
        ConfigurableFileCollection

    @get:OutputDirectory abstract val directory: DirectoryProperty

    @get:Inject abstract val files: FileSystemOperations

    @TaskAction fun copy() {
        files.sync {
            from(notices)
            into(directory.dir("licenses"))
        }
    }
}
val copyNotices = tasks.register<CopyNotices>("copyNotices") {
    notices.from(
        rootProject.file("LICENSE"),
        rootProject.file("docs/licenses/Apache-2.0.txt"),
        rootProject.file("docs/licenses/MPL-2.0.txt")
    )
}
// The manifest of the release app after the merge with those of its libraries, which
// MergedManifestRulesTest reads.
val releaseManifest: RegularFileProperty = objects.fileProperty()
androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(copyNotices, CopyNotices::directory)
        if (variant.name == "release") {
            releaseManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
        }
    }
}

// Robolectric downloads the Android classes of its tests into the home folder of the user. Gradle
// fetches them here instead, so that they are cached with the other libraries and need no folder of
// their own.
val robolectricAndroid: Configuration = configurations.create("robolectricAndroid")
val robolectricFolder = layout.buildDirectory.dir("robolectric")
// The pictures of the picture tests. They are never part of the repository. A run that draws them a
// second time puts them into the folder beside it that -PpicturesFolder names.
val picturesFolder = layout.buildDirectory.dir(
    "picture-tests/" + providers.gradleProperty("picturesFolder").getOrElse("pictures")
)
// Draws every screen of the catalog in every state at every size, text size and theme of the
// matrix, and writes a picture of each to build/picture-tests/pictures. It runs the unit tests that
// are in the package pictures, which the other runs of the unit tests leave out.
tasks.register("pictureTests") {
    group = "verification"
    dependsOn("testDebugUnitTest")
}
val drawsPictures = gradle.startParameter.taskNames.any {
    it.substringAfterLast(':') == "pictureTests"
}

// The unit tests become the picture tests in a build that draws pictures. A build with both names
// would pass without a unit test. A build that writes the lists of the locked libraries names every
// task and runs none of them.
require(
    !drawsPictures || gradle.startParameter.isWriteDependencyLocks ||
        gradle.startParameter.taskNames.none {
            it.substringAfterLast(':') in setOf("test", "testDebugUnitTest", "check", "build")
        }
) { "Run pictureTests in a build of its own. No unit test runs beside it." }
val copyRobolectricAndroid = tasks.register<Sync>("copyRobolectricAndroid") {
    from(robolectricAndroid)
    into(robolectricFolder)
}

/**
 * Gives a task with tests the Android classes of Robolectric from the folder of the build, and lets
 * it print the whole message of a failure, which holds the calls or the seed that led to it.
 */
fun Test.useRobolectricFolder() {
    testLogging.exceptionFormat = TestExceptionFormat.FULL
    dependsOn(copyRobolectricAndroid)
    inputs.dir(robolectricFolder)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricFolder.get().asFile.path)
}

// The checks of the threads are the tests of the package threads. Lincheck changes every class that
// is loaded when a check starts, which takes a minute after thousands of tests and reaches the
// tests that follow. So the unit tests leave the package out, this task runs it alone, and each
// class of it has a process of its own.
val threadChecksPattern = "io.github.yyan115.opentune.threads.*"

// The checks of a pull request run the unit tests of the app in three jobs. The file names the
// classes of the second and of the third one, and the first one runs every other class, so that
// no class is left out.
val partsOfTheUnitTests = providers
    .fileContents(layout.projectDirectory.file("unit-test-parts.txt"))
    .asText
    .map { text ->
        text.lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .associate { line -> line.substringAfter(' ') to line.substringBefore(' ') }
    }
val unitTestPart = providers.gradleProperty("unitTestPart").orNull
require(unitTestPart == null || unitTestPart in listOf("1", "2", "3")) {
    "unitTestPart is 1, 2 or 3, and it is $unitTestPart."
}
tasks.register<Test>("threadChecks") {
    group = "verification"
    description = "Runs the checks of the threads with Lincheck."
    val unitTests = tasks.named<Test>("testDebugUnitTest").get()
    testClassesDirs = unitTests.testClassesDirs
    classpath = unitTests.classpath
    useRobolectricFolder()
    filter.includeTestsMatching(threadChecksPattern)
    setForkEvery(1)
    // The number of the scenarios and of their runs comes from here, and a result of other numbers
    // is no result for them.
    inputs.property(
        "threadChecks",
        listOf("SCENARIOS", "INVOCATIONS", "SEED", "ANDROID").map {
            System.getenv("LINCHECK_$it").orEmpty()
        }
    )
}

android {
    namespace = "io.github.yyan115.opentune"
    // The version of the classes of Android that the code is compiled with, which the libraries ask
    // for. The behaviour of the app on a phone follows targetSdk, which goes up on its own.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig {
        applicationId = "io.github.yyan115.opentune"
        minSdk = 29
        targetSdk = 36
        versionCode = versionParts[0] * 1_000_000 + versionParts[1] * 1_000 + versionParts[2]
        versionName = releaseVersion
        testInstrumentationRunner = "io.github.yyan115.opentune.DeviceTestRunner"
        // The arguments of every run of the device tests. The checks start the tests without Gradle
        // and read the same file.
        Properties().apply { file("device-tests.properties").reader().use(::load) }
            .forEach { (name, value) ->
                testInstrumentationRunnerArguments[name.toString()] = value.toString()
            }
    }
    fun signingValue(name: String) = providers.environmentVariable("OPENTUNE_$name")
    val releaseKeyPath = signingValue("KEYSTORE").orNull
    if (releaseKeyPath != null) {
        signingConfigs.create("release") {
            storeFile = file(releaseKeyPath)
            storePassword = signingValue("STORE_PASSWORD").get()
            keyAlias = signingValue("KEY_ALIAS").getOrElse("opentune")
            keyPassword = signingValue("KEY_PASSWORD").get()
        }
    }
    // A preview app is built like the release app, but it has its own application ID, name and
    // signing key, so that it installs next to the real app and never touches its data.
    val previewKeyPath = signingValue("PREVIEW_KEYSTORE").orNull
    if (previewKeyPath != null) {
        signingConfigs.create("preview") {
            storeFile = file(previewKeyPath)
            storePassword = signingValue("PREVIEW_STORE_PASSWORD").get()
            keyAlias = signingValue("PREVIEW_KEY_ALIAS").getOrElse("preview")
            keyPassword = signingValue("PREVIEW_STORE_PASSWORD").get()
        }
    }
    buildTypes {
        release {
            if (releaseKeyPath != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            // A version with a suffix is never offered as an update, and About shows that this is a
            // preview.
            versionNameSuffix = "-preview"
            signingConfig =
                signingConfigs.getByName(if (previewKeyPath != null) "preview" else "debug")
            matchingFallbacks += "release"
        }
        debug {
            applicationIdSuffix = ".debug"
            // Adds the en-XA and ar-XB test languages, which mark every string that comes from a
            // resource.
            isPseudoLocalesEnabled = true
            // Coverage of the tests slows them down, so it is a switch: ./gradlew -Pcoverage
            // -PlibraryLocks=off :app:createDebugCoverageReport writes the report to
            // app/build/reports/coverage. It adds JaCoCo, which is not in the lock files.
            if (providers.gradleProperty("coverage").isPresent) {
                enableAndroidTestCoverage = true
                enableUnitTestCoverage = true
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // Test helpers that the unit tests and the device tests both use live in one folder.
    sourceSets {
        getByName("test").kotlin.directories += "src/sharedTest/kotlin"
        // The rule tests read the sources through the helper of the core module, which does not
        // depend on the layout of the code.
        getByName("test").kotlin.directories += "../core/src/sourceText/kotlin"
        // The tables of faults of the network run in the unit tests of both modules.
        getByName("test").kotlin.directories += "../core/src/networkFaults/kotlin"
        // The runner that runs the tests of a pull request many times, with its class for the
        // unit tests and the device tests.
        getByName("test").kotlin.directories += "../core/src/repeat/kotlin"
        getByName("test").kotlin.directories += "../core/src/repeatUnit/kotlin"
        // The songs in fragmented MP4 that the tests of the core module read as well.
        getByName("test").resources.directories += "../core/src/test/resources"
        getByName("androidTest").kotlin.directories += "../core/src/repeat/kotlin"
        getByName("androidTest").kotlin.directories += "src/sharedTest/kotlin"
        // The fake TIDAL of the tests builds its answers from real answers of the service, which
        // the tests of the core module read as well.
        getByName("androidTest").assets.directories += "../core/src/test/resources/fixtures"
        // The tests with damaged answers and files of the core module run on Android too, which
        // reads JSON and addresses with code of its own.
        getByName("androidTest").kotlin.directories += "../core/src/brokenInput/kotlin"
        getByName("androidTest").resources.directories += "../core/src/test/resources"
    }
    // The Android Gradle plugin puts a list of the libraries into the app file and encrypts it for
    // Google. The app holds nothing that its users cannot read (scripts/app_file_blocks.py), and
    // the lock files name every library.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    // The list of languages in the system settings follows the values-xx folders.
    androidResources { generateLocaleConfig = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    testOptions {
        animationsDisabled = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            test.useRobolectricFolder()
            test.filter.excludeTestsMatching(threadChecksPattern)
            // The runs of the player and of two accounts take their length and their seed from
            // here, and a result of other runs is no result for them.
            test.inputs.property(
                "playerRuns",
                listOf(
                    "PLAYER_SEED",
                    "PLAYER_SEEDS",
                    "PLAYER_ACTIONS",
                    "OUTPUT_WALK_LENGTH",
                    "OUTPUT_WALK_RUNS",
                    "OUTPUT_WALK_DEPTH",
                    "OUTPUT_WALK_SEED",
                    "CONNECTION_WALK_LENGTH",
                    "CONNECTION_WALK_RUNS",
                    "CONNECTION_WALK_SEED",
                    "PLAYER_WALK_LENGTH",
                    "PLAYER_WALK_PART",
                    "ACCOUNT_SEED",
                    "ACCOUNT_SEEDS",
                    "ACCOUNT_STEPS",
                    "LIBRARY_SEED",
                    "LIBRARY_SEEDS",
                    "HEALTHY_SEED",
                    "HEALTHY_SEEDS",
                    "HEALTHY_STEPS"
                ).map {
                    System.getenv(it).orEmpty()
                }
            )
            test.inputs.property(
                "repeated",
                listOf("REPEAT_TESTS", "REPEAT_RUNS").map { System.getenv(it).orEmpty() }
            )
            // The run of the night cuts every file of the app at every length, and the result of a
            // run that cuts at a few is no result for it.
            test.inputs.property("faultSweep", System.getenv("FAULT_SWEEP").orEmpty())
            // Fifty runs share one process, and each test of the player leaves an app and a player
            // behind.
            if (System.getenv("REPEAT_TESTS") != null) test.maxHeapSize = "2g"
            // The picture tests draw every screen at every size and take minutes, so the unit tests
            // leave them out. The task pictureTests runs them alone, and
            // -PpicturesFilter=NormalScreenPictures* limits a run by hand to the classes of one
            // size.
            val picturePattern = "io.github.yyan115.opentune.pictures.*"
            if (drawsPictures) {
                val filter = providers.gradleProperty("picturesFilter").getOrElse("*")
                test.filter.includeTestsMatching(picturePattern.replace("*", filter))
                test.doFirst { picturesFolder.get().asFile.deleteRecursively() }
                // The pictures are the result, so a run is never taken from the build cache.
                test.outputs.upToDateWhen { false }
                test.outputs.cacheIf { false }
                test.outputs.dir(picturesFolder)
                test.systemProperty("picture.output", picturesFolder.get().asFile.path)
                // -PpicturesScreens names the only screens to draw, with commas. -PpicturesOrder
                // is a number that gives the screens another order. -PpicturesRules=off draws them
                // without the rules, for a run whose pictures are only compared.
                for (name in listOf("Screens", "Order", "Rules")) {
                    providers.gradleProperty("pictures$name").orNull?.let {
                        test.systemProperty("picture.${name.lowercase()}", it)
                    }
                }
                test.systemProperty("roborazzi.test.record", "true")
                test.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
                test.maxHeapSize = "2g"
                test.maxParallelForks = 3
            } else {
                test.filter.excludeTestsMatching(picturePattern)
                val parts = partsOfTheUnitTests.get()
                if (unitTestPart == "1") {
                    parts.keys.forEach { test.filter.excludeTestsMatching(it) }
                } else if (unitTestPart != null) {
                    parts.filterValues { it == unitTestPart }.keys
                        .forEach { test.filter.includeTestsMatching(it) }
                }
                test.inputs.file(releaseManifest)
                test.doFirst {
                    test.systemProperty("releaseManifest", releaseManifest.get().asFile.path)
                }
                // The long walks of the player and of the outputs take most of the time. Two
                // classes share each of them (see Shares.kt), one for each process. A runner has
                // two real cores, and a third process took longer to start than it saved.
                test.maxParallelForks = 2
                // The default collector of garbage works beside the tests, with threads of its own.
                // The simple one takes a tenth less of the processors, which the tests need.
                // The second compiler of Java optimises the code that Robolectric instruments for
                // longer than the tests run it: it took about as much processor time as the tests.
                // Without it Java makes room for 48 MB of compiled code only, which the tests
                // fill, and then it stops compiling and a run stands still, so the room is named.
                test.jvmArgs("-XX:+UseSerialGC")
                test.jvmArgs("-XX:TieredStopAtLevel=1", "-XX:ReservedCodeCacheSize=512m")
            }
        }
    }
    lint {
        abortOnError = true
        checkDependencies = true
    }
}
kotlin {
    jvmToolchain(21)
    // A warning of the compiler fails the build, in the code of the app and in its tests. A
    // result that nobody uses is one, for every function of the project and for those of Kotlin. A
    // call that drops its result on purpose is written as "val _ = call()", and a function whose
    // result is an extra is marked @IgnorableReturnValue. Kotlin has a setting of its own for the
    // checker since 2.5.0, and the older version that CodeQL reads knows only this option.
    compilerOptions {
        allWarningsAsErrors = true
        freeCompilerArgs.add("-Xreturn-value-checker=full")
    }
}
// Kover counts the lines of this module that the unit tests run. These are the tests of
// :app:testDebugUnitTest, which run on the build machine. The tests of the device are not part of
// it, because Kover cannot measure tests that run on a device, so most of the screens count as not
// run. The floor is the share of the day it was set, rounded down to a whole percent. The build
// fails below it, and .github/limits.json lets it only go up.
kover {
    currentProject {
        instrumentation {
            // The picture tests are left out of the coverage, and measuring it makes them a fifth
            // slower.
            disabledForAll = drawsPictures
            // Only the classes of the app count, so only they are measured, and neither the
            // libraries nor the core module, whose own tests measure it. The agent would otherwise
            // count every line of Compose and of the player as well.
            includedClasses.add("io.github.yyan115.opentune.*")
            excludedClasses.add("io.github.yyan115.opentune.core.*")
        }
    }
    reports {
        filters {
            excludes {
                // The Android Gradle plugin writes BuildConfig from the build settings, so no
                // author wrote a line of it.
                classes("io.github.yyan115.opentune.BuildConfig")
            }
        }
        variant("debug") {
            // The fourth job of the unit tests runs none of the tests of the app. It checks the
            // floor on the lines that the other three ran, from the reports that they hand over.
            providers.gradleProperty("coverageOfTheAppTests").orNull?.split(",")?.forEach {
                val report = layout.projectDirectory.file(it).asFile
                require(report.isFile) {
                    "No coverage of a part of the unit tests: $report"
                }
                additionalBinaryReports.add(report)
            }
            verify {
                rule {
                    minBound(12, CoverageUnit.LINE, AggregationType.COVERED_PERCENTAGE)
                }
            }
        }
    }
}
dependencies {
    // The rules of this project for the code, such as that no caught error goes unlogged. Lint
    // checks them with its own.
    lintChecks(project(":lint-rules"))
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.browser)
    implementation(libs.lifecycle.compose)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.coil.network)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.dash)
    implementation(libs.media3.session)
    implementation(libs.media3.hls)
    implementation(libs.media3.ui.compose)
    implementation(libs.media3.datasource)
    implementation(libs.work.runtime)
    testImplementation(libs.json)
    testImplementation(libs.junit)
    testImplementation(libs.lincheck)
    testImplementation(libs.lincheck.agent)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.robolectric)
    robolectricAndroid(libs.robolectric.android)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.test)
    testImplementation(libs.compose.test.accessibility)
    testImplementation(libs.roborazzi)
    testImplementation(libs.media3.test.utils)
    testImplementation(libs.media3.test.utils.robolectric)
    testImplementation(libs.work.testing)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.test)
    androidTestImplementation(libs.compose.test.accessibility)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.rules)
    // The Compose tests bring an older Espresso that cannot run on Android 17.
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation(libs.work.testing)
    androidTestImplementation(libs.mockwebserver)
    androidTestImplementation(libs.kotest.property)
    debugImplementation(libs.compose.test.manifest)
    debugImplementation(libs.compose.tooling)
    constraints {
        implementation(libs.guava.android) {
            because("Media3 asks for 33.3.1, which has the weakness CVE-2026-102554")
        }
        implementation(libs.navigationevent) {
            because("Before 1.2.0 a swipe back that reaches a closed menu closes the app")
        }
        for (configuration in listOf("testImplementation", "androidTestImplementation")) {
            add(configuration, libs.jsoup) {
                because(
                    "The accessibility checks ask for 1.23.1, which has the weakness CVE-2026-75140"
                )
            }
        }
    }
}
