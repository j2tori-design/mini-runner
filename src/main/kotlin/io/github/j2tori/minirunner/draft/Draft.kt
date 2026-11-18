package io.github.j2tori.minirunner.draft

import io.github.j2tori.minirunner.execution.Language
import org.springframework.dao.DuplicateKeyException
import org.springframework.data.annotation.Id
import org.springframework.data.mongodb.core.FindAndModifyOptions
import org.springframework.data.mongodb.core.ReactiveMongoTemplate
import org.springframework.data.mongodb.core.mapping.Document
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.mongodb.core.query.Update
import org.springframework.stereotype.Service
import reactor.core.publisher.Mono
import reactor.util.retry.Retry
import java.time.Clock
import java.time.Instant

/**
 * 학습자 × 문제마다 마지막으로 작성한 코드 한 벌. 중간에 나갔다 와도 이어서 실습할 수 있게 한다.
 * (learnerId, problemId)에 유니크 인덱스가 있어 한 쌍에 문서는 항상 하나다.
 */
@Document("drafts")
data class Draft(
    @Id val id: String? = null,
    val learnerId: String,
    val problemId: String,
    val language: Language,
    val code: String,
    val updatedAt: Instant,
)

@Service
class DraftService(private val template: ReactiveMongoTemplate, private val clock: Clock) {

    /**
     * 있으면 덮어쓰고 없으면 만든다 (upsert). 처음 저장이 동시에 두 번 오면 둘 다 "없음"을 보고 insert를 시도해
     * 한쪽이 유니크 인덱스에 걸릴 수 있다. 그때는 이제 문서가 있으므로 한 번 더 시도하면 update로 처리된다.
     *
     * 한계: 늦게 도착한 오래된 저장이 최신 내용을 덮어쓸 수 있다. 클라이언트 버전 번호를 받아 조건부로 갱신하면 막을 수 있다.
     */
    fun save(learnerId: String, problemId: String, language: Language, code: String): Mono<Draft> =
        template.findAndModify(
            key(learnerId, problemId),
            Update().set("language", language).set("code", code).set("updatedAt", Instant.now(clock)),
            FindAndModifyOptions.options().upsert(true).returnNew(true),
            Draft::class.java,
        ).retryWhen(Retry.max(1).filter { it is DuplicateKeyException })

    fun find(learnerId: String, problemId: String): Mono<Draft> =
        template.findOne(key(learnerId, problemId), Draft::class.java)

    private fun key(learnerId: String, problemId: String) =
        Query(Criteria.where("learnerId").`is`(learnerId).and("problemId").`is`(problemId))
}
