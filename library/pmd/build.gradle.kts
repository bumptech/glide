import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.variant.LibraryAndroidComponentsExtension
import org.gradle.api.plugins.quality.TargetJdk

plugins { pmd }

val library = project(":library")

evaluationDependsOn(":library")

pmd { toolVersion = libs.versions.pmd.get() }

tasks.register<Pmd>("pmd") {
    val compileRelease = library.tasks.named<JavaCompile>("compileReleaseJavaWithJavac")
    val libraryExt = library.extensions.getByType<LibraryExtension>()
    val libraryComponents = library.extensions.getByType<LibraryAndroidComponentsExtension>()

    dependsOn(compileRelease)
    targetJdk = TargetJdk.VERSION_1_7
    ignoreFailures = true

    description = "Run pmd"
    group = "verification"

    // If ruleSets is not empty, it seems to contain some
    // defaults which override rules in the ruleset file...
    ruleSets = emptyList()
    ruleSetFiles = files("${library.projectDir}/pmd-ruleset.xml")
    source(library.files(libraryExt.sourceSets.getByName("main").java.directories))
    classpath = files(compileRelease.map { it.destinationDirectory })
    // Classpath configured for pmd subproject quality checks.
    doFirst {
        classpath =
            (classpath ?: files()) +
                compileRelease.get().classpath +
                files(libraryComponents.sdkComponents.bootClasspath.get())
    }

    // TODO enable this once new Gradle containing this flag is out
    // see https://github.com/gradle/gradle/pull/3125#issuecomment-352442432
    // incrementalAnalysis = true

    reports {
        xml.required.set(true)
        html.required.set(false)
    }
}
