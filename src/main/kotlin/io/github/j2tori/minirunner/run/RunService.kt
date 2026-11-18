package io.github.j2tori.minirunner.run

import io.github.j2tori.minirunner.draft.DraftService
import io.github.j2tori.minirunner.execution.CodeExecutor
import io.github.j2tori.minirunner.execution.ExecutionRequest
import io.github.j2tori.minirunner.execution.ExecutionResult
import io.github.j2tori.minirunner.execution.RunStatus
import io.github.j2tori.minirunner.execution.RunnerProperties
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.dao.DuplicateKeyException
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.FindAndModifyOptions
import org.springframework.data.mongodb.core.ReactiveMongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.mongodb.core.query.Update
import org.springframework.stereotype.Service
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.core.scheduler.Schedulers
import java.time.Clock
import java.time.Instant
import java.util.concurrent.Semaphore

@Service
class RunService(
    private val template: ReactiveMongoTemplate,
    private val executor: CodeExecutor,
    private val drafts: DraftService,
    private val props: RunnerProperties,
    private val meters: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 동시에 실행 중인 개수 상한. 기다리는 줄을 만들지 않고 넘치면 바로 거절한다 (요청이 쌓여 전부 느려지는 것보다 낫다) */
    private val slots = Semaphore(props.maxConcurrent)

    /**
     * 코드 실행 요청.
     *
     * 1. 실행 기록을 RUNNING으로 먼저 insert한다. clientRequestId 유니크 인덱스 덕분에 같은 요청은 한 번만 통과한다.
     *    → 같은 요청이 동시에 여러 번 와도 **실행은 한 번만** 일어난다 (나머지는 그 기록을 그대로 받는다).
     * 2. 임시 저장(draft)을 갱신한다 — 실행한 코드가 곧 마지막으로 작성한 코드.
     * 3. 실행은 블로킹 작업이라 boundedElastic 스케줄러에서 돌린다. 이벤트 루프 스레드에서 돌리면 그동안 다른 요청을 전혀 처리하지 못한다.
     * 4. 결과로 기록을 갱신해서 돌려준다.
     */
    fun submit(input: RunInput): Mono<Run> = Mono.defer {
        require(input.code.isNotBlank()) { "코드가 비어 있습니다" }
        require(input.code.length <= props.maxCodeChars) { "코드는 ${props.maxCodeChars}자 이하여야 합니다" }
        require((input.stdin?.length ?: 0) <= props.maxStdinChars) { "입력은 ${props.maxStdinChars}자 이하여야 합니다" }

        val pending = Run(
            clientRequestId = input.clientRequestId,
            learnerId = input.learnerId,
            problemId = input.problemId,
            language = input.language,
            code = input.code,
            stdin = input.stdin,
            status = RunStatus.RUNNING,
            createdAt = Instant.now(clock),
        )
        template.insert(pending)
            .flatMap { saved ->
                drafts.save(saved.learnerId, saved.problemId, saved.language, saved.code).then(execute(saved))
            }
            .onErrorResume(DuplicateKeyException::class.java) { replay(input) }
    }

    private fun execute(run: Run): Mono<Run> = Mono.defer {
        if (!slots.tryAcquire()) {
            // 기록을 지워야 클라이언트가 같은 clientRequestId로 다시 시도할 수 있다
            return@defer template.remove(Query(Criteria.where("_id").`is`(run.id)), Run::class.java)
                .then(Mono.error(ServerBusyException()))
        }
        Mono.fromCallable { executor.execute(ExecutionRequest(run.language, run.code, run.stdin)) }
            .subscribeOn(Schedulers.boundedElastic())
            .doFinally { slots.release() }
            .onErrorResume { e ->
                log.error("실행 실패 run={}", run.id, e)
                Mono.just(ExecutionResult(RunStatus.SYSTEM_ERROR, "", "실행 환경 오류가 발생했습니다", null, 0, false))
            }
            .doOnNext { meters.counter("runner.executions", "status", it.status.name).increment() }
            .flatMap { result -> complete(run, result) }
    }

    private fun complete(run: Run, result: ExecutionResult): Mono<Run> =
        template.findAndModify(
            Query(Criteria.where("_id").`is`(run.id)),
            Update()
                .set("status", result.status)
                .set("stdout", result.stdout)
                .set("stderr", result.stderr)
                .set("exitCode", result.exitCode)
                .set("durationMs", result.durationMs)
                .set("outputTruncated", result.outputTruncated)
                .set("finishedAt", Instant.now(clock)),
            FindAndModifyOptions.options().returnNew(true),
            Run::class.java,
        )

    /** 이미 받은 요청: 저장된 기록을 돌려준다. 아직 실행 중이면 RUNNING 상태 그대로 (클라이언트는 run(id)로 다시 조회) */
    private fun replay(input: RunInput): Mono<Run> =
        template.findOne(Query(Criteria.where("clientRequestId").`is`(input.clientRequestId)), Run::class.java)
            .switchIfEmpty(Mono.error(ServerBusyException())) // 거절되어 지워진 직후에 온 재시도
            .flatMap { existing ->
                if (existing.sameRequestAs(input)) {
                    Mono.just(existing)
                } else {
                    Mono.error(IdempotencyConflictException("이미 다른 내용으로 처리된 요청 ID입니다: ${input.clientRequestId}"))
                }
            }

    fun find(id: String): Mono<Run> =
        template.findById(id, Run::class.java).switchIfEmpty(Mono.error(NotFoundException("실행 기록이 없습니다: $id")))

    /** 학습자 × 문제의 최근 실행 기록 (최신순) */
    fun history(learnerId: String, problemId: String, last: Int): Flux<Run> {
        require(last in 1..MAX_HISTORY) { "last는 1~$MAX_HISTORY 사이여야 합니다" }
        val query = Query(Criteria.where("learnerId").`is`(learnerId).and("problemId").`is`(problemId))
            .with(Sort.by(Sort.Direction.DESC, "createdAt"))
            .limit(last)
        return template.find(query, Run::class.java)
    }

    companion object {
        const val MAX_HISTORY = 50
    }
}
