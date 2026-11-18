package io.github.j2tori.minirunner.execution

enum class Language { PYTHON }

/**
 * 실행 결과 상태. 학습자에게 "왜 안 됐는지"를 구분해서 보여 주는 것이 목적이다.
 * RUNNING은 실행 기록이 만들어지고 결과가 아직 없는 상태 (같은 요청이 다시 왔을 때 보일 수 있음).
 */
enum class RunStatus {
    RUNNING,
    SUCCESS,
    COMPILE_ERROR,
    RUNTIME_ERROR,
    TIMEOUT,
    MEMORY_EXCEEDED,
    OUTPUT_LIMIT_EXCEEDED,
    /** 실행 환경 자체의 문제 (Docker 데몬 오류 등). 학습자 코드 탓이 아님 */
    SYSTEM_ERROR,
}

data class ExecutionRequest(val language: Language, val code: String, val stdin: String?)

data class ExecutionResult(
    val status: RunStatus,
    val stdout: String,
    val stderr: String,
    val exitCode: Int?,
    val durationMs: Long,
    val outputTruncated: Boolean,
)

/** 코드를 실행하는 방법. 블로킹 호출이므로 요청 스레드(이벤트 루프)가 아닌 별도 스케줄러에서 불러야 한다. */
interface CodeExecutor {
    val type: ExecutorType
    fun execute(request: ExecutionRequest): ExecutionResult
}

/** Docker 데몬 오류처럼 학습자 코드와 무관하게 실행 자체가 실패한 경우 */
class ExecutorFailureException(message: String) : RuntimeException(message)

/** 프로세스 실행 결과 → 상태 판정. 순수 함수라 단위 테스트로 규칙을 고정한다. */
object ResultClassifier {
    private val compileErrors = listOf("SyntaxError", "IndentationError", "TabError")

    /** 컨테이너가 SIGKILL(9)로 끝나면 종료 코드는 128 + 9 = 137. 시간 초과로 우리가 죽인 게 아니면 메모리 초과(OOM killer) */
    const val SIGKILL_EXIT = 137

    fun classify(outcome: ProcessOutcome): RunStatus {
        val lastErrorLine = outcome.stderr.lineSequence().lastOrNull { it.isNotBlank() }?.trim().orEmpty()
        return when {
            outcome.timedOut -> RunStatus.TIMEOUT
            outcome.exitCode == SIGKILL_EXIT || lastErrorLine.startsWith("MemoryError") -> RunStatus.MEMORY_EXCEEDED
            outcome.exitCode != 0 && compileErrors.any { lastErrorLine.startsWith(it) } -> RunStatus.COMPILE_ERROR
            outcome.exitCode != 0 -> RunStatus.RUNTIME_ERROR
            outcome.stdoutTruncated -> RunStatus.OUTPUT_LIMIT_EXCEEDED
            else -> RunStatus.SUCCESS
        }
    }

    fun toResult(outcome: ProcessOutcome): ExecutionResult = ExecutionResult(
        status = classify(outcome),
        stdout = outcome.stdout,
        stderr = outcome.stderr,
        exitCode = outcome.exitCode,
        durationMs = outcome.durationMs,
        outputTruncated = outcome.stdoutTruncated || outcome.stderrTruncated,
    )
}
