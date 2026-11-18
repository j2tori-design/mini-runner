package io.github.j2tori.minirunner

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.graphql.execution.ErrorType
import org.springframework.graphql.test.tester.HttpGraphQlTester
import kotlin.test.assertEquals

/** HTTP로 GraphQL을 호출해 실행 → 기록 → 이어서 실습 흐름을 확인한다 */
class RunGraphQlIntegrationTest : IntegrationTestSupport() {

    @Autowired
    lateinit var graphQl: HttpGraphQlTester

    private fun submit(requestId: String, code: String, problemId: String = "p-graphql", stdin: String? = null) =
        graphQl.document(
            """
            mutation(${'$'}input: RunInput!) { submitRun(input: ${'$'}input) {
                id status stdout stderr exitCode outputTruncated } }
            """,
        ).variable(
            "input",
            mapOf(
                "clientRequestId" to requestId,
                "learnerId" to "learner-1",
                "problemId" to problemId,
                "code" to code,
                "stdin" to stdin,
            ),
        ).execute()

    @Test
    fun `실행하면 결과가 기록되고, 마지막 코드가 임시 저장되어 이어서 볼 수 있다`() {
        val response = submit("graphql-success-1", "name = input()\nprint(f'안녕, {name}')", stdin = "코드잇")
        response.path("submitRun.status").entity(String::class.java).isEqualTo("SUCCESS")
            .path("submitRun.stdout").entity(String::class.java).satisfies { assertEquals("안녕, 코드잇", it.trim()) }
            .path("submitRun.exitCode").entity(Int::class.java).isEqualTo(0)
        val id = response.path("submitRun.id").entity(String::class.java).get()

        graphQl.document("""{ run(id: "$id") { status finishedAt } }""").execute()
            .path("run.status").entity(String::class.java).isEqualTo("SUCCESS")

        graphQl.document("""{ draft(learnerId: "learner-1", problemId: "p-graphql") { code } }""").execute()
            .path("draft.code").entity(String::class.java).isEqualTo("name = input()\nprint(f'안녕, {name}')")
    }

    @Test
    fun `문법 오류와 실행 오류를 구분해서 돌려준다`() {
        submit("graphql-compile-1", "print(", problemId = "p-errors")
            .path("submitRun.status").entity(String::class.java).isEqualTo("COMPILE_ERROR")
        submit("graphql-runtime-1", "[][1]", problemId = "p-errors")
            .path("submitRun.status").entity(String::class.java).isEqualTo("RUNTIME_ERROR")
            .path("submitRun.stderr").entity(String::class.java).satisfies { assert("IndexError" in it) }

        graphQl.document("""{ runs(learnerId: "learner-1", problemId: "p-errors") { status } }""").execute()
            .path("runs[*].status").entityList(String::class.java).containsExactly("RUNTIME_ERROR", "COMPILE_ERROR")
    }

    @Test
    fun `재시도는 같은 기록을 돌려주고, 같은 키에 다른 코드면 BAD_REQUEST`() {
        val first = submit("graphql-retry-1", "print(1)").path("submitRun.id").entity(String::class.java).get()
        val retried = submit("graphql-retry-1", "print(1)").path("submitRun.id").entity(String::class.java).get()
        assertEquals(first, retried)

        submit("graphql-retry-1", "print(2)").errors()
            .satisfy { assertEquals(ErrorType.BAD_REQUEST, it.single().errorType) }
    }

    @Test
    fun `잘못된 입력은 BAD_REQUEST`() {
        submit("short", "print(1)").errors()
            .satisfy { assertEquals(ErrorType.BAD_REQUEST, it.single().errorType) }
        submit("graphql-too-long-1", "x = 1\n".repeat(5_000)).errors()
            .satisfy { assertEquals(ErrorType.BAD_REQUEST, it.single().errorType) }
    }

    @Test
    fun `실행 없이 임시 저장만 할 수 있다`() {
        graphQl.document(
            """mutation { saveDraft(input: { learnerId: "learner-2", problemId: "p-draft", code: "print('draft')" }) { code updatedAt } }""",
        ).execute().path("saveDraft.code").entity(String::class.java).isEqualTo("print('draft')")

        graphQl.document("""{ draft(learnerId: "learner-2", problemId: "p-draft") { code language } }""").execute()
            .path("draft.language").entity(String::class.java).isEqualTo("PYTHON")
    }

    @Test
    fun `실행 제한값을 알려 준다`() {
        graphQl.document("{ runnerLimits { executor timeoutMs maxConcurrent } }").execute()
            .path("runnerLimits.executor").entity(String::class.java).isEqualTo("LOCAL")
            .path("runnerLimits.timeoutMs").entity(Int::class.java).isEqualTo(3000)
            .path("runnerLimits.maxConcurrent").entity(Int::class.java).isEqualTo(2)
    }
}
