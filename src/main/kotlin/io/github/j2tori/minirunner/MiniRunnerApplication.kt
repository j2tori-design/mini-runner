package io.github.j2tori.minirunner

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import java.time.Clock

@SpringBootApplication
@ConfigurationPropertiesScan
class MiniRunnerApplication {
    @Bean
    fun clock(): Clock = Clock.systemUTC()
}

/** 운영 진입점. MongoDB 주소는 MONGODB_URI, 실행 방식은 runner.executor(docker | local)로 정한다. */
fun main(args: Array<String>) {
    runApplication<MiniRunnerApplication>(*args)
}
