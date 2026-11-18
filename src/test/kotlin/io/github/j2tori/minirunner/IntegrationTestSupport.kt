package io.github.j2tori.minirunner

import io.github.j2tori.minirunner.config.EmbeddedMongo
import org.springframework.boot.graphql.test.autoconfigure.tester.AutoConfigureHttpGraphQlTester
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource

/**
 * 통합 테스트 공통 설정: 내장 MongoDB + LOCAL 실행기(어디서나 돌도록), 동시 실행 상한 2.
 * 모든 통합 테스트가 상속해 같은 Spring 컨텍스트를 재사용한다.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["runner.executor=local", "runner.timeout=3s", "runner.max-concurrent=2"],
)
@AutoConfigureHttpGraphQlTester
abstract class IntegrationTestSupport {
    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun mongo(registry: DynamicPropertyRegistry) {
            val uri = EmbeddedMongo.uri()
            registry.add("spring.mongodb.uri") { uri }
            registry.add("spring.data.mongodb.uri") { uri }
        }
    }
}
