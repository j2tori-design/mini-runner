package io.github.j2tori.minirunner.execution

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class ResultClassifierTest {

    private fun outcome(
        exitCode: Int? = 0,
        stderr: String = "",
        timedOut: Boolean = false,
        stdoutTruncated: Boolean = false,
    ) = ProcessOutcome("", stderr, exitCode, timedOut, stdoutTruncated, false, 10)

    @Test
    fun `정상 종료는 SUCCESS`() = assertEquals(RunStatus.SUCCESS, ResultClassifier.classify(outcome()))

    @Test
    fun `시간 초과가 다른 무엇보다 우선`() =
        assertEquals(RunStatus.TIMEOUT, ResultClassifier.classify(outcome(exitCode = null, timedOut = true, stdoutTruncated = true)))

    @Test
    fun `SyntaxError와 IndentationError는 COMPILE_ERROR`() {
        val syntax = "  File \"/tmp/main.py\", line 1\n    print(\n         ^\nSyntaxError: '(' was never closed\n"
        val indent = "  File \"/tmp/main.py\", line 2\n    x = 1\nIndentationError: unexpected indent\n"
        assertEquals(RunStatus.COMPILE_ERROR, ResultClassifier.classify(outcome(exitCode = 1, stderr = syntax)))
        assertEquals(RunStatus.COMPILE_ERROR, ResultClassifier.classify(outcome(exitCode = 1, stderr = indent)))
    }

    @Test
    fun `실행 중 예외는 RUNTIME_ERROR`() {
        val stderr = "Traceback (most recent call last):\n  File \"/tmp/main.py\", line 1\nZeroDivisionError: division by zero\n"
        assertEquals(RunStatus.RUNTIME_ERROR, ResultClassifier.classify(outcome(exitCode = 1, stderr = stderr)))
    }

    @Test
    fun `학습자가 문자열로 SyntaxError를 출력해도 정상 종료면 SUCCESS`() =
        assertEquals(RunStatus.SUCCESS, ResultClassifier.classify(outcome(exitCode = 0, stderr = "SyntaxError: 출력만 함")))

    @Test
    fun `SIGKILL 종료 코드 137 또는 MemoryError는 MEMORY_EXCEEDED`() {
        assertEquals(RunStatus.MEMORY_EXCEEDED, ResultClassifier.classify(outcome(exitCode = 137)))
        assertEquals(RunStatus.MEMORY_EXCEEDED, ResultClassifier.classify(outcome(exitCode = 1, stderr = "Traceback...\nMemoryError\n")))
    }

    @Test
    fun `정상 종료했지만 출력이 잘렸으면 OUTPUT_LIMIT_EXCEEDED`() =
        assertEquals(RunStatus.OUTPUT_LIMIT_EXCEEDED, ResultClassifier.classify(outcome(stdoutTruncated = true)))
}
