import com.android.build.api.dsl.ApplicationBuildType
import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.LibraryBuildType
import com.ncorti.ktfmt.gradle.KtfmtExtension
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.dokka.gradle.DokkaMultiModuleTask
import org.jetbrains.dokka.gradle.DokkaTaskPartial
import se.bjurr.violations.gradle.plugin.ViolationsTask
import se.bjurr.violations.lib.ViolationsReporterDetailLevel
import se.bjurr.violations.lib.model.SEVERITY

buildscript {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }

    val libsCatalog =
        project.extensions.getByType(VersionCatalogsExtension::class.java).named("libs")
    fun lib(alias: String) = libsCatalog.findLibrary(alias).get()

    dependencies {
        classpath(lib("android-gradle"))
        if (!project.hasProperty("DISABLE_ERROR_PRONE")) {
            classpath(lib("errorprone-gradle"))
        }
        classpath(lib("proguard-gradle"))
        classpath(lib("violations"))
        classpath(lib("androidx-benchmark-gradle"))
        classpath(lib("kotlin-gradle"))
        classpath(
            "org.jetbrains.kotlin.plugin.compose:org.jetbrains.kotlin.plugin.compose.gradle.plugin:2.0.20"
        )
        classpath(lib("ksp-gradle-plugin"))
        classpath(lib("coroutines-binarycompat-gradle"))
        classpath(lib("dokka-gradle"))
        classpath(lib("vanniktech"))
        classpath(
            "com.guardsquare:proguard-gradle:" +
                (if (JavaVersion.current().isCompatibleWith(JavaVersion.VERSION_11)) "7.3.2"
                else "7.1.0")
        )
    }
}

plugins { alias(libs.plugins.ktfmt) }

apply(plugin = "org.jetbrains.dokka")

// Decouple CI limits from developer workstation configurations:
// Standard GitHub Actions (GHA) runner VMs are highly resource-constrained (7GB RAM total).
// Under AGP 8.8.0 and Kotlin 2.0.20 compiler daemon peaks, parallel test forks (4GB x 2)
// and the Gradle daemon easily trigger swap thrashing OOM freezes on GHA.
// We dynamically scale down the test heap to 2GB on GHA to prevent VM freezes,
// while retaining the high-performance 4GB heap locally for fast workstation compilations.
extra["TEST_JVM_MEMORY_SIZE"] =
    if (System.getenv("GITHUB_ACTIONS") == "true") "2048M" else "4096M"

// See http://blog.joda.org/2014/02/turning-off-doclint-in-jdk-8-javadoc.html.
if (JavaVersion.current().isJava8Compatible) {
    allprojects {
        tasks.withType<Javadoc>().configureEach {
            (options as CoreJavadocOptions).addStringOption("Xdoclint:none", "-quiet")
        }
    }
}

tasks.named<DokkaMultiModuleTask>("dokkaHtmlMultiModule").configure { moduleName.set("Glide") }

afterEvaluate {
    tasks.named<DokkaMultiModuleTask>("dokkaHtmlMultiModule").configure {
        pluginsMapConfiguration.set(
            mapOf(
                "org.jetbrains.dokka.base.DokkaBase" to
                    """{
          "customStyleSheets": ["$projectDir/static/logo-styles.css"],
          "customAssets" : ["$projectDir/static/logo-icon.svg", "$projectDir/static/glide_circle_logo.png"]
         }"""
            )
        )
    }
}

val excludedFromDokkaAndKtfmt =
    setOf(
        "testutil",
        "flickr",
        "giphy",
        "imgur",
        "svg",
        "gallery",
        "contacturi",
        "test",
        "gif_decoder",
        "gifencoder",
        "compiler",
        "benchmark",
        "integrationtest",
        "instrumentation",
        "glide-parent",
        "integration",
        "samples",
        "third_party",
    )

subprojects {
    val subproject = this

    // Exclude packages not intended for public use.
    if (subproject.name in excludedFromDokkaAndKtfmt) {
        afterEvaluate {
            subproject.apply(plugin = "org.jetbrains.dokka")

            subproject.tasks.named("dokkaHtmlPartial").configure { enabled = false }
        }
    } else {
        apply(plugin = "com.ncorti.ktfmt.gradle")
        configure<KtfmtExtension> { kotlinLangStyle() }

        afterEvaluate {
            subproject.apply(plugin = "org.jetbrains.dokka")

            subproject.tasks.named<DokkaTaskPartial>("dokkaHtmlPartial").configure {
                dokkaSourceSets {
                    if (subproject.plugins.hasPlugin("java") && "ksp" != subproject.name) {
                        if (findByName("main") == null) {
                            register("main") {
                                val sourceSets =
                                    subproject.extensions.getByType<SourceSetContainer>()
                                sourceRoots.from(sourceSets.getByName("main").java.srcDirs)
                            }
                        }
                    }
                }
            }
        }
    }

    afterEvaluate {
        if (subproject.plugins.hasPlugin("com.android.application")) {
            subproject.dependencies {
                // Hack around some version mismatches:
                // https://stackoverflow.com/questions/75263047/duplicate-class-in-kotlin-android
                add("implementation", platform(libs.kotlin.bom))
            }
        }
    }

    tasks.withType<JavaCompile>().configureEach {
        // gifencoder is a legacy project that has a ton of warnings and is basically never
        // modified, so we're not going to worry about cleaning it up.
        // Imgur uses generated code from dagger that has warnings.
        if ("gifencoder" != subproject.name && "imgur" != subproject.name) {
            options.compilerArgs.addAll(
                listOf(
                    // Treat all warnings as errors.
                    if (subproject.hasProperty("DISABLE_ERROR_PRONE")) "-nowarn" else "-Werror",
                    // Enable all warnings.
                    "-Xlint:all",
                    // Disable warnings about source 7 being obsolete.
                    "-Xlint:-options",
                    // Java expects every annotation to have a processor, but we use
                    // javax.annotation.Nullable, which doesn't have one.
                    "-Xlint:-processing",
                    // See https://github.com/google/dagger/issues/945
                    // and https://bugs.openjdk.java.net/browse/JDK-8190452
                    "-Xlint:-classfile",
                    // Disable deprecation warnings for ViewTarget/BaseTarget for now.
                    "-Xlint:-deprecation",
                )
            )
        }
    }

    tasks.withType<Test>().configureEach {
        if (name.contains("Release")) {
            enabled = false
        }
        // Limit parallel test execution to a single fork on GHA to prevent
        // concurrent memory starvations alongside compiling daemons.
        if (System.getenv("GITHUB_ACTIONS") == "true") {
            maxParallelForks = 1
        }
        testLogging { exceptionFormat = TestExceptionFormat.FULL }
        javaLauncher.set(
            subproject.extensions.getByType<JavaToolchainService>().launcherFor {
                languageVersion.set(JavaLanguageVersion.of(21))
            }
        )
    }

    // Avoid issues like #2452.
    tasks.withType<Jar>().configureEach { duplicatesStrategy = DuplicatesStrategy.FAIL }

    apply(plugin = "checkstyle")

    configure<CheckstyleExtension> {
        toolVersion = "8.45.1"
        configFile = rootProject.file("checkstyle.xml")
        configProperties["checkStyleConfigDir"] = rootProject.rootDir
    }

    tasks.register<Checkstyle>("checkstyle") {
        source("src")
        include("**/*.java")
        exclude("**/gen/**")
        // Caught by the violations plugin.
        isIgnoreFailures = true

        // empty classpath
        classpath = files()
    }

    apply(plugin = "se.bjurr.violations.violations-gradle-plugin")

    tasks.register<ViolationsTask>("violations") {
        setMinSeverity(SEVERITY.INFO)
        setDetailLevel(ViolationsReporterDetailLevel.VERBOSE)
        setMaxViolations(6)
        setDiffMaxViolations(0)

        // Formats are listed here: https://github.com/tomasbjerre/violations-lib
        val dir = "${layout.buildDirectory.get().asFile.absolutePath}/reports"
        // Ensure the directory exists to prevent the Violations task from failing if no reports
        // were generated yet.
        file(dir).mkdirs()
        setViolations(
            listOf(
                listOf("PMD", dir, ".*pmd.*\\.xml\$", "PMD"),
                listOf("ANDROIDLINT", dir, ".*lint-results\\.xml\$", "AndroidLint"),
                listOf("CHECKSTYLE", dir, ".*checkstyle.*\\.xml\$", "Checkstyle"),
            )
        )
    }

    afterEvaluate {
        val androidExtension = subproject.extensions.findByType<CommonExtension>()
        if (androidExtension != null && subproject.name != "pmd") {
            androidExtension.apply {
                lint.apply {
                    warningsAsErrors = true
                    quiet = true
                    // Caught by the violations plugin.
                    abortOnError = false
                }

                // We don't need a BuildConfig constants class.
                buildFeatures.buildConfig = false

                // Signing isn't relevant to a library. Our signing is done via
                // a GPG key at upload time, there's no APK to sign.
                val debugSigningConfig = signingConfigs.getByName("debug")
                buildTypes.named("release") {
                    when (this) {
                        is LibraryBuildType -> signingConfig = debugSigningConfig
                        is ApplicationBuildType -> signingConfig = debugSigningConfig
                    }
                }
            }
        }

        subproject.tasks.findByName("check")?.apply {
            dependsOn("checkstyle")
            finalizedBy("violations")
        }
    }
}
