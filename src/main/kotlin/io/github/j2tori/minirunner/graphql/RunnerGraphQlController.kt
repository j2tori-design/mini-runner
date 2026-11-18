package io.github.j2tori.minirunner.graphql

import io.github.j2tori.minirunner.draft.Draft
import io.github.j2tori.minirunner.draft.DraftService
import io.github.j2tori.minirunner.execution.CodeExecutor
import io.github.j2tori.minirunner.execution.RunnerProperties
import io.github.j2tori.minirunner.run.DraftInput
import io.github.j2tori.minirunner.run.NotFoundException
import io.github.j2tori.minirunner.run.Run
import io.github.j2tori.minirunner.run.RunInput
import io.github.j2tori.minirunner.run.RunService
import jakarta.validation.Valid
import org.springframework.graphql.data.method.annotation.Argument
import org.springframework.graphql.data.method.annotation.MutationMapping
import org.springframework.graphql.data.method.annotation.QueryMapping
import org.springframework.stereotype.Controller
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono

data class RunnerLimits(
    val executor: String,
    val timeoutMs: Long,
    val memoryMb: Int,
    val maxConcurrent: Int,
    val maxCodeChars: Int,
    val maxStdinChars: Int,
    val maxOutputBytes: Int,
)

@Controller
class RunnerGraphQlController(
    private val runs: RunService,
    private val drafts: DraftService,
    private val executor: CodeExecutor,
    private val props: RunnerProperties,
) {
    @QueryMapping
    fun run(@Argument id: String): Mono<Run> =
        runs.find(id).onErrorResume(NotFoundException::class.java) { Mono.empty() }

    @QueryMapping
    fun runs(@Argument learnerId: String, @Argument problemId: String, @Argument last: Int): Flux<Run> =
        runs.history(learnerId, problemId, last)

    @QueryMapping
    fun draft(@Argument learnerId: String, @Argument problemId: String): Mono<Draft> =
        drafts.find(learnerId, problemId)

    @QueryMapping
    fun runnerLimits(): RunnerLimits = RunnerLimits(
        executor = executor.type.name,
        timeoutMs = props.timeout.toMillis(),
        memoryMb = props.memoryMb,
        maxConcurrent = props.maxConcurrent,
        maxCodeChars = props.maxCodeChars,
        maxStdinChars = props.maxStdinChars,
        maxOutputBytes = props.maxOutputBytes,
    )

    @MutationMapping
    fun submitRun(@Argument @Valid input: RunInput): Mono<Run> = runs.submit(input)

    @MutationMapping
    fun saveDraft(@Argument @Valid input: DraftInput): Mono<Draft> = Mono.defer {
        require(input.code.length <= props.maxCodeChars) { "코드는 ${props.maxCodeChars}자 이하여야 합니다" }
        drafts.save(input.learnerId, input.problemId, input.language, input.code)
    }
}
