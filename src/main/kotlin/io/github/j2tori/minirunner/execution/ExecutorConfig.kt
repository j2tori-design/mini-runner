package io.github.j2tori.minirunner.execution

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class ExecutorConfig {
    @Bean
    fun codeExecutor(props: RunnerProperties): CodeExecutor = when (props.executor) {
        ExecutorType.DOCKER -> DockerExecutor(props)
        ExecutorType.LOCAL -> LocalProcessExecutor(props)
    }
}
