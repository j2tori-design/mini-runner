package io.github.j2tori.minirunner.execution

import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 프로세스 실행·입출력·시간 제한·출력 제한 처리 (격리는 DockerExecutorTest에서) */
class LocalProcessExecutorTest {

    private val executor = LocalProcessExecutor(
        RunnerProperties(executor = ExecutorType.LOCAL, timeout = Duration.ofSeconds(2), maxOutputBytes = 1024),
    )

    private fun run(code: String, stdin: String? = null) = executor.execute(ExecutionRequest(Language.PYTHON, code, stdin))

    @Test
    fun `표준 입력을 읽고 한글을 그대로 출력한다`() {
        val result = run("n = int(input())\nprint('결과', n * 2)", stdin = "21\n")
        assertEquals(RunStatus.SUCCESS, result.status)
        assertEquals("결과 42", result.stdout.trim())
        assertEquals(0, result.exitCode)
    }

    @Test
    fun `문법 오류는 COMPILE_ERROR이고 줄 번호가 보인다`() {
        val result = run("print('a')\nprint(\n")
        assertEquals(RunStatus.COMPILE_ERROR, result.status)
        assertTrue(result.stderr.contains("main.py"), result.stderr)
    }

    @Test
    fun `예외는 RUNTIME_ERROR이고 traceback이 남는다`() {
        val result = run("print('before')\n1 / 0")
        assertEquals(RunStatus.RUNTIME_ERROR, result.status)
        assertEquals("before", result.stdout.trim())
        assertTrue(result.stderr.contains("ZeroDivisionError"), result.stderr)
    }

    @Test
    fun `무한 루프는 시간 제한에서 끊긴다`() {
        val result = run("while True:\n    pass")
        assertEquals(RunStatus.TIMEOUT, result.status)
        assertTrue(result.durationMs < 5_000, "durationMs=${result.durationMs}")
    }

    @Test
    fun `출력이 상한을 넘으면 잘라서 보관하고, 파이프가 막히지 않아 끝까지 실행된다`() {
        // 약 1MB 출력 — 읽지 않으면 파이프 버퍼(약 64KB)가 차서 자식이 멈춘다
        val result = run("for i in range(10000):\n    print('x' * 100)")
        assertEquals(RunStatus.OUTPUT_LIMIT_EXCEEDED, result.status)
        assertTrue(result.outputTruncated)
        assertEquals(1024, result.stdout.toByteArray().size)
    }

    @Test
    fun `입력을 읽지 않는 프로그램에 큰 입력을 줘도 멈추지 않는다`() {
        val result = run("print('ok')", stdin = "1\n".repeat(200_000))
        assertEquals(RunStatus.SUCCESS, result.status)
    }
}
