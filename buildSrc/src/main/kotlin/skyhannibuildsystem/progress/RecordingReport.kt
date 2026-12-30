package skyhannibuildsystem.progress

import jdk.jfr.consumer.RecordedEvent
import jdk.jfr.consumer.RecordingFile
import java.nio.file.Path
import java.util.EnumMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit
import kotlin.time.toKotlinDuration

enum class RecordedWork(val title: String, private vararg val markers: String) {
    LOOM("loom", "net.fabricmc.loom."),
    KSP_CLASSPATH("ksp classpath", "org.jetbrains.kotlin.gradle.internal.kapt.incremental."),
    KOTLIN_CLASSPATH("kotlin classpath", "org.jetbrains.kotlin.gradle.internal.transforms."),
    KSP("ksp", "com.google.devtools.ksp.", "ksp."),
    REFERENCE_INDEX("ide index", "org.jetbrains.kotlin.buildtools.internal.cri."),
    CODEGEN("codegen", "org.jetbrains.kotlin.backend.jvm.codegen.ClassCodegen."),
    FIR_TO_IR("fir2ir", "org.jetbrains.kotlin.fir.backend."),
    CHECKERS("checkers", "org.jetbrains.kotlin.fir.pipeline.AnalyseKt.runCheckers"),
    RESOLVE("resolve", "org.jetbrains.kotlin.fir.pipeline.AnalyseKt.runResolution"),
    RAW_FIR("parsing", "org.jetbrains.kotlin.fir.lightTree.", "org.jetbrains.kotlin.fir.builder."),
    LOWERING("lowering", "org.jetbrains.kotlin.backend."),
    INCREMENTAL("incremental", "org.jetbrains.kotlin.incremental."),
    JAVAC("javac", "com.sun.tools.javac."),
    SHADOW("shadow", "com.github.jengelman."),
    CACHE_PACKING("cache packing", "org.gradle.caching.internal.packaging."),
    HASHING("hashing", "org.gradle.internal.snapshot.", "org.gradle.internal.fingerprint."),
    DELETE("delete outputs", "org.gradle.internal.file.impl.DefaultDeleter."),
    ;

    fun matches(frame: String) = markers.any { frame.startsWith(it) }
}

class RecordingReport(private val file: Path) {

    private class Samples {
        val slots = mutableSetOf<Long>()
        val methods = mutableMapOf<String, Int>()
    }

    private val work = EnumMap<RecordedWork, Samples>(RecordedWork::class.java)
    private val pauses = mutableMapOf<String, Duration>()
    private val jit = mutableListOf<RecordedEvent>()

    fun lines(): List<String> {
        RecordingFile(file).use { while (it.hasMoreEvents()) read(it.readEvent()) }
        return buildList {
            work.entries.sortedByDescending { it.value.slots.size }.mapTo(this) { describe(it.key, it.value) }
            pauses.entries.sortedByDescending { it.value }.mapTo(this) { "gc ${it.key}  ${it.value.seconds()}" }
            if (jit.isNotEmpty()) add("jit  ${(jit.last().jitTime() - jit.first().jitTime()).seconds()}")
        }
    }

    private fun read(event: RecordedEvent) {
        when (event.eventType.name) {
            "jdk.ExecutionSample", "jdk.NativeMethodSample" -> readSample(event)
            "jdk.GarbageCollection" -> pauses.merge(
                event.getString("cause"),
                event.getDuration("sumOfPauses").toKotlinDuration(),
                Duration::plus,
            )
            "jdk.CompilerStatistics" -> jit.add(event)
        }
    }

    private fun readSample(event: RecordedEvent) {
        val javaFrames = event.stackTrace?.frames.orEmpty().filter { it.isJavaFrame }
        val frames = javaFrames.map { "${it.method.type.name}.${it.method.name}" }
        val kind = RecordedWork.entries.firstOrNull { frames.any(it::matches) } ?: return
        val samples = work.getOrPut(kind) { Samples() }
        samples.slots.add(event.startTime.toEpochMilli() / SLOT.inWholeMilliseconds)
        val method = frames.first { frame -> LIBRARIES.none { frame.startsWith(it) } }
        samples.methods.merge(method.split(".").takeLast(2).joinToString("."), 1, Int::plus)
    }

    private fun describe(kind: RecordedWork, samples: Samples): String {
        val total = samples.methods.values.sum()
        val hottest = samples.methods.entries.sortedByDescending { it.value }.take(HOTTEST)
        val shares = hottest.joinToString(" | ") { "${it.key} ${100 * it.value / total}%" }
        return "${kind.title}  ${(SLOT * samples.slots.size).seconds()} | $shares"
    }

    private fun RecordedEvent.jitTime() = getDuration("totalTimeSpent").toKotlinDuration()

    private fun Duration.seconds() = toString(DurationUnit.SECONDS, decimals = 1)

    private companion object {
        val SLOT = 100.milliseconds
        val LIBRARIES = listOf("java.", "javax.", "jdk.", "sun.", "kotlin.", "com.google.common.")
        const val HOTTEST = 4
    }
}
