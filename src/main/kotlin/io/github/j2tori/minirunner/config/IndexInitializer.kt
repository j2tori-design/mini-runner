package io.github.j2tori.minirunner.config

import io.github.j2tori.minirunner.draft.Draft
import io.github.j2tori.minirunner.run.Run
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.data.domain.Sort
import org.springframework.data.mongodb.core.ReactiveMongoTemplate
import org.springframework.data.mongodb.core.index.Index
import org.springframework.stereotype.Component
import reactor.core.publisher.Mono

/**
 * 요청을 받기 전에 인덱스를 확실히 만들어 둔다. 유니크 인덱스는 성능이 아니라 정확성(중복 방지)을 위한 것이라
 * 애너테이션 자동 생성에 맡기지 않고 기동 단계에서 명시적으로 만든다. (readiness는 이 작업이 끝난 뒤에 UP)
 */
@Component
class IndexInitializer(private val template: ReactiveMongoTemplate) : ApplicationRunner {
    override fun run(args: ApplicationArguments) {
        val runs = template.indexOps(Run::class.java)
        val drafts = template.indexOps(Draft::class.java)
        Mono.`when`(
            runs.createIndex(Index().on("clientRequestId", Sort.Direction.ASC).unique().named("clientRequestId_unique")),
            runs.createIndex(
                Index().on("learnerId", Sort.Direction.ASC).on("problemId", Sort.Direction.ASC)
                    .on("createdAt", Sort.Direction.DESC).named("learner_problem_recent"),
            ),
            drafts.createIndex(
                Index().on("learnerId", Sort.Direction.ASC).on("problemId", Sort.Direction.ASC)
                    .unique().named("learner_problem_unique"),
            ),
        ).block()
    }
}
