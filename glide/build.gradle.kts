import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.variant.LibraryAndroidComponentsExtension

/**
 * This module is used for two things:
 * - Compiling a single unified set of javadocs for Glide
 * - Providing a jar version of Glide for internal libraries, like Glide's annotation processor.
 *
 * Previously this module was used to produce a release jar for Glide, but we've long since stopped
 * releasing the jar. Now all release artifacts come from the upload script, which uploads aars for
 * each production submodule.
 */
plugins { id("java") }

// The paths of Android projects that should be included only in Javadoc, not in the jar.
fun getAndroidPathsForJavadoc() =
    listOf(
        ":integration:concurrent",
        ":integration:gifencoder",
        ":integration:okhttp",
        ":integration:okhttp3",
        ":integration:recyclerview",
        ":integration:volley",
        ":library",
        ":mocks",
        ":third_party:disklrucache",
        ":third_party:gif_decoder",
    )

fun getAndroidPathsForJar() =
    listOf(":library", ":third_party:disklrucache", ":third_party:gif_decoder")

// The paths of Java projects that should be included only in Javadoc, not in the jar.
fun getJavaPathsForJavadoc() = listOf(":annotation")

(getAndroidPathsForJavadoc() + getJavaPathsForJavadoc()).forEach { evaluationDependsOn(it) }

fun asProjects(paths: List<String>): List<Project> = paths.map { project(it) }

fun getAndroidSdkDirectory(): String =
    project(":library")
        .extensions
        .getByType<LibraryAndroidComponentsExtension>()
        .sdkComponents
        .sdkDirectory
        .get()
        .asFile
        .absolutePath

fun getAndroidCompileSdkVersion(): String =
    "android-${project(":library").extensions.getByType<LibraryExtension>().compileSdk}"

fun getAndroidProjectsForJavadoc(): List<Project> = asProjects(getAndroidPathsForJavadoc())

fun getSourceFilesForJavadoc() =
    getAndroidProjectsForJavadoc().map { proj ->
        proj.files(
            proj.extensions.getByType<CommonExtension>().sourceSets.getByName("main").java.directories
        )
    }

fun getAndroidJar(): String =
    "${getAndroidSdkDirectory()}/platforms/${getAndroidCompileSdkVersion()}/android.jar"

base { archivesName.set("${property("POM_ARTIFACT_ID")}-${property("VERSION_NAME")}") }

// Generate javadocs and sources containing batched documentation and sources for all internal
// projects.
val javadocTask =
    tasks.register<Javadoc>("releaseJavadoc") {
        source(getSourceFilesForJavadoc())

        doFirst {
            classpath =
                project.files(
                    getAndroidJar(),
                    getAndroidProjectsForJavadoc().map { proj ->
                        proj.tasks.named<JavaCompile>("compileReleaseJavaWithJavac").get().classpath
                    },
                    // Finds dependencies of Android packages that would otherwise be
                    // ignored (Volley in particular)
                    getAndroidProjectsForJavadoc().map { proj ->
                        proj.file("build/intermediates/javac/release/classes")
                    },
                )
        }

        (options as StandardJavadocDocletOptions).apply {
            links("https://docs.oracle.com/javase/7/docs/api/")
            links("https://developer.android.com/reference")
        }

        exclude("**/R.java")
    }

val cleanJavadocTask =
    tasks.register<Delete>("cleanReleaseJavadoc") {
        delete(javadocTask.map { it.destinationDir })
    }

tasks.named("clean").configure { dependsOn(cleanJavadocTask) }

val javadocJarTask =
    tasks.register<Jar>("releaseJavadocJar") {
        archiveClassifier.set("javadoc")
        from(javadocTask.map { it.destinationDir })
        dependsOn(javadocTask)
    }

getAndroidProjectsForJavadoc().forEach { proj ->
    javadocTask.configure { dependsOn(proj.tasks.named("compileReleaseSources")) }
    tasks.named("jar").configure { dependsOn(proj.tasks.named("compileReleaseSources")) }
}

tasks.named<Jar>("jar").configure {
    from(
        files(
            asProjects(getAndroidPathsForJar()).map { proj ->
                proj.tasks
                    .named<JavaCompile>("compileReleaseJavaWithJavac")
                    .flatMap { it.destinationDirectory }
            }
        )
    )
    exclude("**/R.class")
    exclude("**/R\$*.class")
    exclude("android/**")
    exclude("**/BuildConfig.class")
}

tasks.named("assemble").configure { dependsOn(javadocJarTask) }
