import groovy.json.JsonSlurper
import java.security.MessageDigest
import org.cyclonedx.model.Component

plugins {
    alias(libs.plugins.cyclonedx)
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.compose.multiplatform) apply false
}

val choplabVersion = providers.gradleProperty("choplabVersion").orElse("0.0.0-dev")

allprojects {
    group = "com.choplab"
    version = rootProject.providers.gradleProperty("choplabVersion").orElse("0.0.0-dev").get()
    // Development CLIs and forked tests can initialize ORT without the application entry point.
    tasks.withType<JavaExec>().configureEach { environment("ORT_DISABLE_TELEMETRY", "1") }
    tasks.withType<Test>().configureEach { environment("ORT_DISABLE_TELEMETRY", "1") }
}

// Source launches and tests can load JNI before packaging. Check their actual
// classpaths, including executions from a reused Gradle configuration cache.
private class VerifyOnnxRuntime(private val pins: File) : Action<Task> {
    override fun execute(task: Task) {
        val classpath = when (task) {
            is JavaExec -> task.classpath
            is Test -> task.classpath
            else -> error("Unsupported desktop runtime task")
        }
        val upstream = (JsonSlurper().parse(pins) as Map<*, *>)["upstream"] as Map<*, *>
        val version = (upstream["coordinate"] as String).substringAfterLast(':')
        val jar = classpath.files.singleOrNull { it.name.startsWith("onnxruntime-") && it.extension == "jar" }
        check(jar != null && jar.name == "onnxruntime-$version.jar" && jar.length() == (upstream["bytes"] as Number).toLong()) {
            "Missing or unexpected ONNX Runtime JAR on the desktop classpath"
        }
        val digest = MessageDigest.getInstance("SHA-256")
        jar.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        check(digest.digest().joinToString("") { "%02x".format(it) } == upstream["sha256"]) {
            "ONNX Runtime JAR does not match its reviewed digest"
        }
    }
}

subprojects {
    if (name in setOf("desktop", "jvm", "jvm-core")) {
        val pins = rootProject.file("config/desktop-onnxruntime.json")
        val guard = VerifyOnnxRuntime(pins)
        tasks.withType<Test>().configureEach {
            inputs.file(pins).withPathSensitivity(PathSensitivity.NONE)
            doFirst(guard)
        }
        // The comparison renderer and Compose MCP server have separate classpaths without ORT.
        tasks.withType<JavaExec>().matching { it.path !in setOf(":jvm:renderDemo", ":desktop:hotMcpServer") }.configureEach {
            inputs.file(pins).withPathSensitivity(PathSensitivity.NONE)
            doFirst(guard)
        }
    }
}

tasks.cyclonedxDirectBom {
    projectType = Component.Type.APPLICATION
    componentGroup = "com.choplab"
    componentName = "ChopLab"
    componentVersion = choplabVersion.get()
}

tasks.cyclonedxBom {
    projectType = Component.Type.APPLICATION
    componentGroup = "com.choplab"
    componentName = "ChopLab"
    componentVersion = choplabVersion.get()
}
