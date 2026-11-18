package io.github.j2tori.minirunner.execution

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

enum class ExecutorType { DOCKER, LOCAL }

/** 실행 제한값. application.properties의 runner.* 로 바꿀 수 있다. */
@ConfigurationProperties("runner")
data class RunnerProperties(
    /** DOCKER: 컨테이너로 격리해 실행 (기본). LOCAL: 같은 머신의 python 프로세스로 실행 — 격리 없음, 개발·테스트 전용 */
    val executor: ExecutorType = ExecutorType.DOCKER,
    /** 실행 시간 제한 (컨테이너 기동 시간 포함, 벽시계 기준) */
    val timeout: Duration = Duration.ofSeconds(5),
    val memoryMb: Int = 128,
    val cpus: Double = 0.5,
    /** 컨테이너 안 프로세스·스레드 수 상한 (fork 폭탄 방지) */
    val pidsLimit: Int = 64,
    /** 동시에 실행할 수 있는 최대 개수. 넘으면 기다리게 하지 않고 바로 SERVER_BUSY로 거절한다 */
    val maxConcurrent: Int = 4,
    val maxCodeChars: Int = 20_000,
    val maxStdinChars: Int = 10_000,
    /** stdout·stderr 각각 이만큼만 보관하고 나머지는 읽어서 버린다 */
    val maxOutputBytes: Int = 64 * 1024,
    val dockerImage: String = "python:3.12-alpine",
    val localPython: String = if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3",
)
