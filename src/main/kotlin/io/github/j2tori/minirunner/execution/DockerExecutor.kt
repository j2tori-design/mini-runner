package io.github.j2tori.minirunner.execution

import org.slf4j.LoggerFactory
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 실행마다 새 컨테이너를 띄워 학습자 코드를 격리해서 실행한다.
 *
 * 격리 옵션
 * - --network none              외부 접속 차단
 * - --memory / --memory-swap    메모리 상한 (swap으로 우회 금지). 넘으면 커널 OOM killer가 SIGKILL → 종료 코드 137
 * - --cpus, --pids-limit        CPU 독점·fork 폭탄 방지
 * - --read-only + --tmpfs /tmp  루트 파일시스템 쓰기 금지, /tmp만 작은 메모리 디스크
 * - --user 65534 (nobody), --cap-drop ALL, no-new-privileges  권한 최소화
 * - --pull never                이미지가 없을 때 실행 중에 내려받느라 시간 제한을 넘기지 않게 (미리 docker pull)
 *
 * 코드는 명령줄 인자가 아니라 환경변수로 넘기고, 컨테이너 안에서 /tmp/main.py로 쓴 뒤 그 파일을 실행한다.
 * 그래야 traceback에 학습자 코드의 줄 번호와 내용이 그대로 나오고, stdin은 학습자 프로그램의 input()에 쓸 수 있다.
 */
class DockerExecutor(private val props: RunnerProperties) : CodeExecutor {
    private val log = LoggerFactory.getLogger(javaClass)
    private val runner = ProcessRunner(props.maxOutputBytes)

    override val type = ExecutorType.DOCKER

    override fun execute(request: ExecutionRequest): ExecutionResult {
        val name = "runner-" + UUID.randomUUID()
        val outcome = runner.run(
            command = command(name),
            timeout = props.timeout,
            stdin = request.stdin,
            environment = mapOf(CODE_ENV to request.code),
            // docker CLI 프로세스를 죽여도 컨테이너는 계속 돈다. 컨테이너를 직접 kill해야 한다 (--rm이라 kill 후 자동 삭제)
            onTimeout = { kill(name) },
        )
        // docker run 자체가 실패하면 종료 코드 125 + "docker:"로 시작하는 메시지 (데몬 오류, 이미지 없음 등)
        if (outcome.exitCode == 125 && outcome.stderr.contains("docker:")) {
            log.error("docker run 실패: {}", outcome.stderr.trim())
            throw ExecutorFailureException("실행 환경 오류")
        }
        return ResultClassifier.toResult(outcome)
    }

    fun command(name: String): List<String> = listOf(
        "docker", "run", "--rm", "-i",
        "--name", name,
        "--pull", "never",
        "--network", "none",
        "--memory", "${props.memoryMb}m",
        "--memory-swap", "${props.memoryMb}m",
        "--cpus", props.cpus.toString(),
        "--pids-limit", props.pidsLimit.toString(),
        "--read-only",
        "--tmpfs", "/tmp:rw,size=16m,mode=1777",
        "--user", "65534:65534",
        "--cap-drop", "ALL",
        "--security-opt", "no-new-privileges",
        "--workdir", "/tmp",
        "-e", CODE_ENV, // 값은 docker CLI의 환경변수에서 가져온다 (명령줄·ps에 코드가 노출되지 않음)
        props.dockerImage,
        "python", "-X", "utf8", "-c", BOOTSTRAP,
    )

    private fun kill(name: String) {
        runCatching {
            val p = ProcessBuilder("docker", "kill", name).redirectErrorStream(true).start()
            p.inputStream.readAllBytes()
            p.waitFor(5, TimeUnit.SECONDS)
        }.onFailure { log.warn("컨테이너 {} 종료 실패", name, it) }
    }

    companion object {
        const val CODE_ENV = "RUNNER_CODE"

        /** 코드를 /tmp/main.py로 쓰고, 환경변수에서 지운 뒤 파이썬 프로세스를 그 파일로 교체(execv)한다 */
        val BOOTSTRAP = listOf(
            "import os, sys",
            "with open('/tmp/main.py', 'w', encoding='utf-8') as f: f.write(os.environ.pop('$CODE_ENV'))",
            "os.execv(sys.executable, [sys.executable, '-I', '-B', '-X', 'utf8', '/tmp/main.py'])",
        ).joinToString("\n")

        fun dockerAvailable(): Boolean = runCatching {
            val p = ProcessBuilder("docker", "info").redirectErrorStream(true).start()
            p.inputStream.readAllBytes()
            p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0
        }.getOrDefault(false)
    }
}
