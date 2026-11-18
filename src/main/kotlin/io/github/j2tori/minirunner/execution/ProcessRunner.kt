package io.github.j2tori.minirunner.execution

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.time.Duration
import java.util.concurrent.TimeUnit

data class ProcessOutcome(
    val stdout: String,
    val stderr: String,
    /** 시간 초과로 강제 종료했으면 null */
    val exitCode: Int?,
    val timedOut: Boolean,
    val stdoutTruncated: Boolean,
    val stderrTruncated: Boolean,
    val durationMs: Long,
)

/**
 * 외부 프로세스를 시간 제한·출력 제한과 함께 실행한다.
 *
 * 주의한 점
 * - stdout·stderr를 각각 별도 스레드에서 계속 읽는다. 한쪽만 읽거나 다 읽지 않으면 OS 파이프 버퍼(리눅스 약 64KB)가 차서
 *   자식 프로세스가 write에서 멈추고, 부모는 waitFor에서 기다리는 교착 상태가 된다.
 * - 출력은 상한까지만 보관하고 나머지는 읽어서 버린다 (메모리 보호 + 교착 방지).
 * - stdin 쓰기도 별도 스레드에서 한다. 자식이 입력을 읽지 않으면 쓰기가 막혀 시간 제한 타이머가 시작조차 못 할 수 있다.
 * - 스레드는 JDK 21 가상 스레드라 실행 하나당 3개를 써도 부담이 작다.
 */
class ProcessRunner(private val maxOutputBytes: Int) {

    fun run(
        command: List<String>,
        timeout: Duration,
        stdin: String? = null,
        environment: Map<String, String> = emptyMap(),
        workDir: File? = null,
        onTimeout: () -> Unit = {},
    ): ProcessOutcome {
        val builder = ProcessBuilder(command)
        workDir?.let { builder.directory(it) }
        builder.environment().putAll(environment)

        val startedAt = System.nanoTime()
        val process = builder.start()

        val out = LimitedCollector(process.inputStream, maxOutputBytes)
        val err = LimitedCollector(process.errorStream, maxOutputBytes)
        val readers = listOf(Thread.ofVirtual().start(out), Thread.ofVirtual().start(err))
        Thread.ofVirtual().start {
            // 자식이 먼저 끝나 파이프가 닫히면 쓰기가 실패할 수 있다 — 무시해도 되는 상황
            runCatching { process.outputStream.use { os -> stdin?.let { os.write(it.toByteArray(Charsets.UTF_8)) } } }
        }

        val finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)
        if (!finished) {
            onTimeout()
            process.destroyForcibly()
            process.waitFor(5, TimeUnit.SECONDS)
        }
        val durationMs = (System.nanoTime() - startedAt) / 1_000_000
        readers.forEach { it.join(Duration.ofSeconds(2)) }

        return ProcessOutcome(
            stdout = out.text(),
            stderr = err.text(),
            exitCode = if (finished) process.exitValue() else null,
            timedOut = !finished,
            stdoutTruncated = out.truncated,
            stderrTruncated = err.truncated,
            durationMs = durationMs,
        )
    }

    private class LimitedCollector(private val input: InputStream, private val limit: Int) : Runnable {
        private val buffer = ByteArrayOutputStream()

        @Volatile
        var truncated = false
            private set

        override fun run() {
            val chunk = ByteArray(8192)
            runCatching {
                input.use {
                    while (true) {
                        val n = it.read(chunk)
                        if (n < 0) break
                        synchronized(this) {
                            val room = limit - buffer.size()
                            if (room > 0) buffer.write(chunk, 0, minOf(n, room))
                            if (n > room) truncated = true // 상한을 넘은 부분은 버리되 끝까지 읽는다
                        }
                    }
                }
            }
        }

        fun text(): String = synchronized(this) { buffer.toString(Charsets.UTF_8) }
    }
}
