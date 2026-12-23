plugins { kotlin("jvm"); kotlin("plugin.serialization") }
kotlin { jvmToolchain(17) }
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation(kotlin("test-junit"))
}
tasks.register<JavaExec>("verifyImport") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.qbiexyz.mypocketfinance.core.ImportVerificationKt")
    doFirst {
        args(rootProject.file(providers.gradleProperty("importFile").get()).absolutePath)
    }
}

// Never included in check/test/CI; real API usage requires the user's explicit permission.
tasks.register<JavaExec>("evaluateAi") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.qbiexyz.mypocketfinance.ai.AiEvaluationKt")
    doFirst {
        args(rootProject.file(providers.gradleProperty("aiResults").get()).absolutePath)
        providers.gradleProperty("aiMode").orNull?.let { args(it) }
    }
}
