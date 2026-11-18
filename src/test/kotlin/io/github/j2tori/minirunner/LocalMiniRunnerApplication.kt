package io.github.j2tori.minirunner

import io.github.j2tori.minirunner.config.EmbeddedMongo
import org.springframework.boot.runApplication

/**
 * Docker·MongoDB 설치 없이 로컬에서 띄우는 진입점: `./gradlew bootTestRun`
 * 내장 MongoDB + LOCAL 실행기(격리 없음). 테스트 소스라 운영 jar에는 없다.
 */
fun main(args: Array<String>) {
    EmbeddedMongo.startAndRegister()
    System.setProperty("runner.executor", "local")
    runApplication<MiniRunnerApplication>(*args)
}
