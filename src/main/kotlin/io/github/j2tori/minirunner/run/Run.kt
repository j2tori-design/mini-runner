package io.github.j2tori.minirunner.run

import io.github.j2tori.minirunner.execution.Language
import io.github.j2tori.minirunner.execution.RunStatus
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import org.springframework.data.annotation.Id
import org.springframework.data.mongodb.core.mapping.Document
import java.time.Instant

/** 실행 한 번의 기록. 실행 전에 RUNNING으로 먼저 저장하고, 끝나면 결과로 갱신한다. */
@Document("runs")
data class Run(
    @Id val id: String? = null,
    /** 클라이언트가 요청마다 만드는 멱등성 키 (유니크 인덱스) */
    val clientRequestId: String,
    val learnerId: String,
    val problemId: String,
    val language: Language,
    val code: String,
    val stdin: String?,
    val status: RunStatus,
    val stdout: String? = null,
    val stderr: String? = null,
    val exitCode: Int? = null,
    val durationMs: Long? = null,
    val outputTruncated: Boolean = false,
    val createdAt: Instant,
    val finishedAt: Instant? = null,
) {
    /** 같은 멱등성 키로 온 요청이 처음 요청과 같은 내용인가 */
    fun sameRequestAs(input: RunInput): Boolean =
        learnerId == input.learnerId &&
            problemId == input.problemId &&
            language == input.language &&
            code == input.code &&
            stdin == input.stdin
}

private const val ID_PATTERN = "[A-Za-z0-9_-]{1,64}"

data class RunInput(
    @field:Pattern(regexp = "[A-Za-z0-9_-]{8,64}", message = "요청 ID는 영문·숫자·-·_ 8~64자입니다 (예: UUID)")
    val clientRequestId: String,
    @field:NotBlank @field:Pattern(regexp = ID_PATTERN, message = "learnerId 형식이 올바르지 않습니다")
    val learnerId: String,
    @field:NotBlank @field:Pattern(regexp = ID_PATTERN, message = "problemId 형식이 올바르지 않습니다")
    val problemId: String,
    val language: Language = Language.PYTHON,
    val code: String,
    val stdin: String? = null,
)

data class DraftInput(
    @field:NotBlank @field:Pattern(regexp = ID_PATTERN, message = "learnerId 형식이 올바르지 않습니다")
    val learnerId: String,
    @field:NotBlank @field:Pattern(regexp = ID_PATTERN, message = "problemId 형식이 올바르지 않습니다")
    val problemId: String,
    val language: Language = Language.PYTHON,
    val code: String,
)

/** 동시 실행 상한에 걸림. 클라이언트는 같은 clientRequestId로 잠시 뒤 다시 시도하면 된다 */
class ServerBusyException : RuntimeException("실행 요청이 많습니다. 잠시 후 다시 시도해 주세요")

/** 같은 멱등성 키로 다른 내용의 요청이 온 경우 */
class IdempotencyConflictException(message: String) : RuntimeException(message)

class NotFoundException(message: String) : RuntimeException(message)
