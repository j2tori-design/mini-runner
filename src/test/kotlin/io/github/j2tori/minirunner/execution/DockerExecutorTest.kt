package io.github.j2tori.minirunner.execution

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIf
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 컨테이너 격리가 실제로 동작하는지 확인한다. Docker가 있는 환경(CI)에서만 실행된다.
 * 사전 준비: docker pull python:3.12-alpine
 */
@EnabledIf("dockerAvailable")
class DockerExecutorTest {

    private val executor = DockerExecutor(RunnerProperties())

    private fun run(code: String, stdin: String? = null) = executor.execute(ExecutionRequest(Language.PYTHON, code, stdin))

    private fun leftoverContainers(): String {
        val p = ProcessBuilder("docker", "ps", "-aq", "--filter", "name=runner-").redirectErrorStream(true).start()
        val out = p.inputStream.readAllBytes().toString(Charsets.UTF_8).trim()
        p.waitFor(10, TimeUnit.SECONDS)
        return out
    }

    @Test
    fun `표준 입력·출력, 실행 시간 측정`() {
        val result = run("print(int(input()) * 2)", stdin = "21")
        assertEquals(RunStatus.SUCCESS, result.status, result.stderr)
        assertEquals("42", result.stdout.trim())

        // 컨테이너 기동을 포함한 실행 시간 (README에 기록하는 값)
        val durations = (1..5).map { run("print('hi')").durationMs }.sorted()
        println("[measure] docker hello-world durationMs=$durations median=${durations[2]}")
    }

    @Test
    fun `traceback에 학습자 코드의 줄 번호와 내용이 보인다`() {
        val result = run("x = 1\nprint(x / 0)")
        assertEquals(RunStatus.RUNTIME_ERROR, result.status)
        assertTrue(result.stderr.contains("/tmp/main.py\", line 2"), result.stderr)
        assertTrue(result.stderr.contains("print(x / 0)"), result.stderr)
    }

    @Test
    fun `무한 루프 - 시간 초과 후 컨테이너가 남지 않는다`() {
        val result = run("while True:\n    pass")
        assertEquals(RunStatus.TIMEOUT, result.status)
        println("[measure] docker timeout durationMs=${result.durationMs}")

        // docker kill 후 --rm으로 삭제되기까지 잠깐 걸릴 수 있다
        val deadline = System.currentTimeMillis() + 10_000
        while (leftoverContainers().isNotEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(200)
        assertEquals("", leftoverContainers(), "시간 초과된 컨테이너가 남아 있으면 안 된다")
    }

    @Test
    fun `메모리 상한(128MB)을 넘으면 MEMORY_EXCEEDED`() {
        // 실제로 바이트를 채워야 페이지가 할당된다 (b'a' * n은 메모리를 실제로 씀)
        val result = run("data = b'a' * (512 * 1024 * 1024)\nprint(len(data))")
        assertEquals(RunStatus.MEMORY_EXCEEDED, result.status, "exit=${result.exitCode} stderr=${result.stderr}")
    }

    @Test
    fun `네트워크는 차단된다`() {
        // DNS 조회는 환경에 따라 실패하기까지 오래 걸릴 수 있어서, IP로 바로 접속을 시도한다
        val result = run(
            "import socket\nsocket.create_connection(('1.1.1.1', 80), timeout=2)\nprint('connected')",
        )
        val detail = "status=${result.status} stdout=${result.stdout} stderr=${result.stderr}"
        assertTrue("connected" !in result.stdout, detail)
        assertEquals(RunStatus.RUNTIME_ERROR, result.status, detail)
        assertTrue(result.stderr.contains("OSError") || result.stderr.contains("unreachable"), detail)
    }

    @Test
    fun `루트 파일시스템에는 쓸 수 없고 tmp에만 쓸 수 있다`() {
        val result = run(
            """
            open('/tmp/ok.txt', 'w').write('ok')
            print(open('/tmp/ok.txt').read())
            open('/home/hack.txt', 'w').write('x')
            """.trimIndent(),
        )
        assertEquals(RunStatus.RUNTIME_ERROR, result.status)
        assertEquals("ok", result.stdout.trim())
        assertTrue(result.stderr.contains("Error"), result.stderr) // Read-only file system 또는 Permission denied
    }

    @Test
    fun `프로세스·스레드 수 상한 - 스레드를 무한히 만들 수 없다`() {
        val result = run(
            """
            import threading, time
            threads = []
            for i in range(1000):
                t = threading.Thread(target=time.sleep, args=(10,), daemon=True)
                t.start()
                threads.append(t)
            print('started', len(threads))
            """.trimIndent(),
        )
        assertEquals(RunStatus.RUNTIME_ERROR, result.status, result.stdout)
        assertTrue(result.stderr.contains("can't start new thread"), result.stderr)
    }

    @Test
    fun `학습자 코드가 환경변수로 노출되지 않는다`() {
        val result = run("import os\nprint(os.environ.get('RUNNER_CODE'))")
        assertEquals("None", result.stdout.trim())
    }

    companion object {
        @JvmStatic
        fun dockerAvailable(): Boolean = DockerExecutor.dockerAvailable()
    }
}
