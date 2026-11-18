package io.github.j2tori.minirunner.execution

import org.slf4j.LoggerFactory
import java.nio.file.Files

/**
 * 같은 머신에서 python 프로세스로 바로 실행한다. 시간·출력 제한만 있고 격리(네트워크·파일·메모리)는 없다.
 * Docker가 없는 개발 PC와 통합 테스트용. 운영에서는 쓰지 않는다.
 */
class LocalProcessExecutor(private val props: RunnerProperties) : CodeExecutor {
    private val runner = ProcessRunner(props.maxOutputBytes)

    override val type = ExecutorType.LOCAL

    init {
        LoggerFactory.getLogger(javaClass).warn("LOCAL 실행기: 격리 없이 실행합니다 (개발·테스트 전용)")
    }

    override fun execute(request: ExecutionRequest): ExecutionResult {
        val dir = Files.createTempDirectory("mini-runner-")
        try {
            Files.writeString(dir.resolve("main.py"), request.code)
            val outcome = runner.run(
                command = listOf(props.localPython, "-I", "-B", "-X", "utf8", "main.py"),
                timeout = props.timeout,
                stdin = request.stdin,
                workDir = dir.toFile(),
            )
            return ResultClassifier.toResult(outcome)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
