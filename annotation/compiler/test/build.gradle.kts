import org.gradle.api.tasks.util.PatternFilterable

plugins { id("com.android.library") }

android {
    namespace = "com.bumptech.glide.annotation.compiler.test"
    compileSdk = libs.versions.compile.sdk.version.get().toInt()

    defaultConfig { minSdk = libs.versions.min.sdk.version.get().toInt() }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    sourceSets {
        getByName("test") {
            resources {
                // *.java is excluded by default...
                (this as PatternFilterable).setExcludes(emptyList<String>())
            }
            // TODO: Re-enable these tests after fixing import orders.
            java {
                (this as PatternFilterable).exclude(
                    "**/AppGlideModuleWithExcludesTest.java",
                    "**/AppGlideModuleWithLibraryInPackageTest.java",
                    "**/AppGlideModuleWithMultipleExcludesTest.java",
                    "**/EmptyAppAndLibraryGlideModulesTest.java",
                    "**/GlideExtensionWithOptionTest.java",
                    "**/GlideExtensionWithTypeTest.java",
                )
            }
        }
    }

    testOptions {
        unitTests { all { testTask -> testTask.maxParallelForks = 2 } }
    }
}

afterEvaluate {
    tasks.named("lint").configure { enabled = false }
    tasks.named("compileReleaseJavaWithJavac").configure { enabled = false }
}

// This special test only submodule exists because adding the :glide dependency seems to break
// the annotation processor dependency chain for the internal sample apps. It's also somewhat
// easier to parse as a separate module given the existing complexity here and in the compiler
// build.gradle file.
dependencies {
    testImplementation(project(":glide"))
    testImplementation(project(":annotation:compiler"))
    testImplementation(libs.junit)
    testImplementation(libs.javapoet)
    testImplementation(libs.findbugs.jsr305)
    // Using 0.10 of compile-testing is required for Android Studio to function, but not for the
    // gradle build. Not yet clear why, but it looks like some kind of version conflict between
    // javapoet, guava and/or truth.
    // noinspection GradleDependency
    testImplementation("com.google.testing.compile:compile-testing:0.10") {
        // We don't use this and including it requires us to list it separatel which would be
        // confusing.
        exclude(group = "com.google.auto.value", module = "auto-value")
    }
    testImplementation(libs.androidx.annotation)
    testImplementation(libs.androidx.fragment)
    // TODO: Find some way to include a similar dependency on java 9+ and re-enable these tests in
    // gradle.
    // testImplementation(files(Jvm.current().getJre().homeDir.getAbsolutePath()+"/lib/rt.jar"))

    testAnnotationProcessor(project(":annotation:compiler"))
    testAnnotationProcessor(libs.autoservice)
}

val regenerateTestResources =
    tasks.register("regenerateTestResources") {
        group = "Verification"
        description =
            "Regenerates all test resource files under annotation/compiler/test/src/test/resources that are compared against the current output to detect regressions"
        doFirst {
            println("Regenerating test resources....")
        }
        doLast { println("Finished regenerating test resources") }
    }

tasks.withType<Test>().configureEach {
    val regeneratePath = projectDir
    doFirst {
        if (gradle.taskGraph.hasTask(":annotation:compiler:test:regenerateTestResources")) {
            systemProperties["com.bumptech.glide.annotation.compiler.test.regenerate.path"] =
                regeneratePath
        }
    }
}

afterEvaluate {
    regenerateTestResources.configure { finalizedBy(tasks.named("testDebugUnitTest")) }
}
