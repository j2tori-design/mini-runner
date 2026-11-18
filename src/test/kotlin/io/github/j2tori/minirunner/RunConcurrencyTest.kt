package io.github.j2tori.minirunner

import io.github.j2tori.minirunner.draft.Draft
import io.github.j2tori.minirunner.draft.DraftService
import io.github.j2tori.minirunner.execution.Language
import io.github.j2tori.minirunner.run.Run
import io.github.j2tori.minirunner.run.RunInput
import io.github.j2tori.minirunner.run.RunService
import io.github.j2tori.minirunner.run.ServerBusyException
import io.micrometer.core.instrument.MeterRegistry
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.mongodb.core.ReactiveMongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.core.scheduler.Schedulers
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 동시 요청에서의 정확성.
 * - 같은 실행 요청이 동시에 와도 코드는 한 번만 실행된다
 * - 동시 실행 상한(테스트 설정 2)을 넘는 요청은 SERVER_BUSY로 거절되고, 같은 키로 다시 시도할 수 있다
 * - 같은 학습자·문제의 임시 저장이 동시에 와도 문서는 하나다
 */
class RunConcurrencyTest : IntegrationTestSupport() {

    @Autowired lateinit var runs: RunService
    @Autowired lateinit var drafts: DraftService
    @Autowired lateinit var template: ReactiveMongoTemplate
    @Autowired lateinit var meters: MeterRegistry

    private fun executions(): Double = meters.find("runner.executions").counters().sumOf { it.count() }

    private fun stored(requestId: String): Long =
        template.count(Query(Criteria.where("clientRequestId").`is`(requestId)), Run::class.java).block()!!

    private fun input(requestId: String, code: String, problemId: String = "p-concurrency") =
        RunInput(requestId, "learner-c", problemId, Language.PYTHON, code)

    @Test
    fun `같은 실행 요청이 동시에 5번 와도 코드는 한 번만 실행된다`() {
        val before = executions()
        // 실행이 1초 걸리게 해서, 나머지 요청이 실행 도중에 도착하게 한다
        val request = input("concurrent-same-1", "import time\ntime.sleep(1)\nprint('done')")

        val results = Flux.range(0, 5)
            .flatMap({ runs.submit(request).subscribeOn(Schedulers.parallel()) }, 5)
            .collectList()
            .block()!!

        assertEquals(5, results.size)
        assertEquals(1, results.map { it.id }.toSet().size, "모두 같은 실행 기록을 가리켜야 한다")
        assertEquals(1, stored("concurrent-same-1"))
        assertEquals(before + 1, executions(), "실행은 한 번만")
    }

    @Test
    fun `동시 실행 상한을 넘으면 바로 거절되고, 같은 키로 다시 시도하면 실행된다`() {
        val code = "import time\ntime.sleep(1.5)\nprint('ok')"
        val outcomes = Flux.range(0, 4)
            .flatMap({ i ->
                runs.submit(input("busy-$i-request", code, problemId = "p-busy-$i"))
                    .map { "ok:$i" }
                    .onErrorResume(ServerBusyException::class.java) { Mono.just("busy:$i") }
                    .subscribeOn(Schedulers.parallel())
            }, 4)
            .collectList()
            .block()!!

        val busy = outcomes.filter { it.startsWith("busy") }
        assertEquals(2, outcomes.count { it.startsWith("ok") }, outcomes.toString())
        assertEquals(2, busy.size, outcomes.toString())

        // 거절된 요청은 기록이 지워져 있어서, 같은 키로 재시도하면 정상 실행된다
        val retryIndex = busy.first().substringAfter(":")
        assertEquals(0, stored("busy-$retryIndex-request"))
        val retried = runs.submit(input("busy-$retryIndex-request", code, problemId = "p-busy-$retryIndex")).block()!!
        assertEquals("ok", retried.stdout?.trim())
    }

    @Test
    fun `같은 학습자·문제의 임시 저장이 동시에 10번 와도 문서는 하나이고 오류가 없다`() {
        val saved = Flux.range(0, 10)
            .flatMap({ i -> drafts.save("learner-d", "p-draft-race", Language.PYTHON, "print($i)").subscribeOn(Schedulers.parallel()) }, 10)
            .collectList()
            .block()!!

        assertEquals(10, saved.size)
        val count = template.count(
            Query(Criteria.where("learnerId").`is`("learner-d").and("problemId").`is`("p-draft-race")),
            Draft::class.java,
        ).block()!!
        assertEquals(1, count)
        assertTrue(drafts.find("learner-d", "p-draft-race").block()!!.code.startsWith("print("))
    }
}
