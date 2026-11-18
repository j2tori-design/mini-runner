# mini-runner

[![CI](https://github.com/j2tori-design/mini-runner/actions/workflows/ci.yml/badge.svg)](https://github.com/j2tori-design/mini-runner/actions/workflows/ci.yml)

브라우저 코딩 실습용 **미니 코드 실행기** — **Kotlin · Spring WebFlux · Spring for GraphQL · MongoDB · Docker**

학습자가 작성한 Python 코드를 **격리된 컨테이너**에서 실행하고, 결과를 **왜 안 됐는지까지 구분해서** 돌려줍니다.
실행한 코드는 자동으로 남아서 나중에 **이어서 실습**할 수 있습니다.
"실행 결과와 오류가 정확하게 전달되고, 중간에 그만둬도 진도가 남는 실습 환경"을 작게 만들어 본 프로젝트입니다.

## 무엇을 하나

| 기능 | 내용 |
|---|---|
| 격리 실행 | 실행마다 새 컨테이너. 네트워크 차단, 메모리 128MB, CPU 0.5, 프로세스 64개, 읽기 전용 파일시스템, nobody 사용자 |
| 결과 분류 | `SUCCESS` / `COMPILE_ERROR` / `RUNTIME_ERROR` / `TIMEOUT` / `MEMORY_EXCEEDED` / `OUTPUT_LIMIT_EXCEEDED` / `SYSTEM_ERROR` |
| 오류 전달 | traceback에 학습자 코드의 **줄 번호와 내용**이 그대로 나옴 (`/tmp/main.py", line 2`) |
| 표준 입력 | `stdin`으로 넘긴 값이 `input()`으로 읽힘 |
| 이어서 실습 | 실행할 때마다 마지막 코드가 `draft`로 저장됨, 실행 없이 `saveDraft`도 가능 |
| 중복 요청 | 같은 `clientRequestId`는 **한 번만 실행** — 재시도·더블클릭에도 같은 기록을 돌려줌 |
| 과부하 | 동시 실행 상한(기본 4)을 넘으면 기다리게 하지 않고 바로 `SERVER_BUSY` → 같은 키로 재시도 |

## 실행

| 방법 | 명령 | 필요한 것 |
|---|---|---|
| 로컬 (설치 없이) | `./gradlew bootTestRun` | JDK 21, Python 3 — 내장 MongoDB + **LOCAL 실행기(격리 없음)** |
| 실제 격리 실행 | `docker pull python:3.12-alpine` 후 `MONGODB_URI=mongodb://... ./gradlew bootRun` | Docker, MongoDB |
| 테스트 | `./gradlew test` | Docker가 없으면 Docker 격리 테스트 8개는 건너뜀 (CI에서는 전부 실행) |

GraphiQL: http://localhost:8080/graphiql

```graphql
# 실행
mutation { submitRun(input: {
  clientRequestId: "0b6f6c1e-5f0e-4a5e-9d0f-1c2b3a4d5e6f",
  learnerId: "learner-1", problemId: "sum-two",
  code: "a, b = map(int, input().split())\nprint(a + b)", stdin: "3 4" }) {
  status stdout stderr exitCode durationMs } }

# 이어서 실습: 마지막 코드
{ draft(learnerId: "learner-1", problemId: "sum-two") { code updatedAt } }

# 최근 실행 기록
{ runs(learnerId: "learner-1", problemId: "sum-two", last: 5) { status durationMs createdAt } }
```

## 구조

```
execution/ProcessRunner.kt         프로세스 실행: 시간 제한, 출력 상한, stdin, 파이프 교착 방지
execution/DockerExecutor.kt        컨테이너 격리 실행, 시간 초과 시 컨테이너 kill
execution/LocalProcessExecutor.kt  Docker 없는 개발·테스트용 (격리 없음)
execution/Execution.kt             결과 상태와 분류 규칙 (ResultClassifier)
run/RunService.kt                  실행 요청 처리: 멱등성, 동시 실행 상한, 기록 갱신
draft/Draft.kt                     학습자 × 문제별 마지막 코드 (upsert)
config/IndexInitializer.kt         유니크 인덱스를 기동 단계에서 생성
graphql/                           스키마 매핑, 오류 분류(BAD_REQUEST / SERVER_BUSY / NOT_FOUND)
```

## 설계하면서 고민한 것

### 1. WebFlux 안에서 블로킹 작업 다루기

컨테이너 실행은 수 초 동안 스레드를 붙잡는 블로킹 작업입니다. WebFlux의 이벤트 루프 스레드는 CPU 코어 수만큼밖에 없어서,
여기서 실행하면 그동안 다른 요청을 하나도 처리하지 못합니다. 그래서 실행은 `Schedulers.boundedElastic()`으로 넘기고,
**세마포어로 동시 실행 개수를 제한**했습니다. 상한을 넘는 요청은 줄을 세우지 않고 바로 거절합니다.
줄을 세우면 요청이 몰릴 때 모든 학습자의 응답이 함께 느려지고, 클라이언트 타임아웃 뒤에 실행되는 낭비도 생기기 때문입니다.

### 2. 같은 실행 요청이 여러 번 올 때

실행 기록을 **먼저 `RUNNING`으로 insert**하고, `clientRequestId`의 유니크 인덱스가 중복을 막게 했습니다.
insert에 성공한 요청만 실행하고, 중복 키 오류를 받은 요청은 이미 있는 기록을 그대로 돌려받습니다(실행 중이면 `RUNNING`).
그래서 같은 요청 5개가 동시에 와도 **코드는 한 번만 실행됩니다**. 테스트에서는 Micrometer 카운터로 실행 횟수를 확인합니다.
상한 초과로 거절할 때는 기록을 지워서, 클라이언트가 같은 키로 다시 시도할 수 있게 했습니다.

### 3. 프로세스 입출력에서 생기는 교착

자식 프로세스의 stdout을 읽지 않으면 OS 파이프 버퍼(리눅스 약 64KB)가 차서, 자식은 write에서 멈추고 부모는 종료를 기다리는 교착 상태가 됩니다.
그래서 stdout·stderr를 **각각 별도 스레드(JDK 21 가상 스레드)에서 끝까지 읽고**, 상한(64KB)을 넘는 부분은 버립니다.
stdin 쓰기도 별도 스레드에서 합니다. 프로그램이 입력을 읽지 않으면 쓰기가 막혀서 시간 제한 타이머가 시작되지도 못하기 때문입니다.
두 경우 모두 테스트로 확인합니다(1MB 출력, 읽지 않는 프로그램에 400KB 입력).

### 4. 시간 초과 처리

`docker run` CLI 프로세스를 죽여도 **컨테이너는 계속 돕니다**. 그래서 시간 초과 시 `docker kill <이름>`으로 컨테이너를 직접 종료하고,
`--rm`으로 자동 삭제되게 했습니다. CI에서는 테스트가 끝난 뒤 `runner-` 컨테이너가 하나도 남지 않았는지 확인합니다.

### 5. 결과를 어떻게 분류하나

| 상황 | 판정 근거 |
|---|---|
| 시간 초과 | 우리가 타이머로 종료함 (다른 무엇보다 우선) |
| 메모리 초과 | 종료 코드 137(= 128 + SIGKILL, cgroup OOM killer) 또는 `MemoryError` |
| 문법 오류 | 0이 아닌 종료 + stderr 마지막 줄이 `SyntaxError` / `IndentationError` / `TabError` |
| 실행 오류 | 그 밖의 0이 아닌 종료 |
| 출력 초과 | 정상 종료했지만 출력이 상한을 넘어 잘림 |

판정 규칙은 순수 함수(`ResultClassifier`)로 분리해서 단위 테스트로 고정했습니다.
학습자가 `print("SyntaxError")`처럼 문자열만 출력하고 정상 종료하면 `SUCCESS`입니다.

### 6. 코드 전달 방법

코드를 명령줄 인자로 넘기면 `ps`로 보이고 길이 제한도 있습니다. 환경변수로 넘긴 뒤, 컨테이너 안의 짧은 부트스트랩이
`/tmp/main.py`로 쓰고 **환경변수에서 지운 다음** 그 파일로 파이썬 프로세스를 교체(`execv`)합니다.
그래서 traceback에 줄 내용이 보이고, stdin은 학습자 프로그램이 그대로 씁니다. 학습자 코드에서 환경변수가 보이지 않는 것도 테스트로 확인합니다.

## 테스트

| 테스트 | 확인하는 것 | 실행 환경 |
|---|---|---|
| `ResultClassifierTest` (7) | 상태 판정 규칙 | 어디서나 |
| `LocalProcessExecutorTest` (6) | 입출력·한글, 문법/실행 오류, 시간 초과, 출력 상한, 입력을 안 읽는 프로그램 | Python 3 |
| `DockerExecutorTest` (8) | 네트워크 차단, 메모리 초과, 읽기 전용 파일시스템, 스레드 수 제한, 시간 초과 후 컨테이너 정리, 환경변수 비노출, traceback | **Docker (CI)** |
| `RunGraphQlIntegrationTest` (6) | GraphQL 흐름, 이어서 실습, 재시도, 입력 검증 | 내장 MongoDB |
| `RunConcurrencyTest` (3) | 동시 중복 요청 → 실행 1번, 상한 초과 → 거절 후 재시도, 임시 저장 경쟁 | 내장 MongoDB |

### 측정값 (GitHub Actions `ubuntu-latest`, CI 2회)

| 항목 | 값 |
|---|---|
| `print('hi')` 실행 — 컨테이너 기동·종료 포함 | 5회 중앙값 **214ms / 224ms** (범위 210~243ms) |
| 무한 루프 → 시간 초과 판정까지 | **5.07초** (제한 5초 + 컨테이너 kill) |
| 시간 초과 후 남은 `runner-` 컨테이너 | **0개** (CI 마지막 단계에서 확인) |

학습자 코드가 거의 즉시 끝나는 경우에도 약 0.2초는 컨테이너를 띄우고 정리하는 비용입니다. 아래 warm pool이 줄이려는 부분이 이것입니다.

## 한계와 다음 단계

- **Docker 소켓 권한**: 이 서비스가 컨테이너를 띄우려면 Docker 데몬 권한이 필요한데, 이는 사실상 호스트 root 권한입니다.
  그래서 이 서비스 자체는 컨테이너 이미지로 만들지 않았습니다. 운영이라면 실행 전용 노드를 따로 두거나, gVisor·Firecracker 같은
  더 강한 샌드박스, 또는 Kubernetes Job으로 실행을 분리하는 방식을 검토해야 합니다.
- **컨테이너 기동 시간**: 실행마다 새 컨테이너를 띄우므로 기동 시간(위 측정에서 약 0.2초)이 응답 시간에 더해지고, 시간 제한(5초)에도 포함됩니다.
  미리 띄워 둔 컨테이너 풀(warm pool)을 쓰면 줄일 수 있지만, 실행 사이에 상태가 남지 않게 정리하는 문제가 생깁니다.
- **중간에 서버가 죽으면** 기록이 `RUNNING`으로 남습니다. 오래된 `RUNNING`을 정리하는 작업이 필요합니다.
- **임시 저장 순서**: 늦게 도착한 오래된 저장이 최신 코드를 덮어쓸 수 있습니다. 클라이언트 버전 번호로 조건부 갱신하면 막을 수 있습니다.
- **인증 없음**: `learnerId`를 입력으로 받습니다. 실제로는 인증 토큰에서 꺼내야 합니다.
- **언어**: Python만 지원합니다. 언어별 이미지와 컴파일 단계(Java 등)를 추가하는 구조로 확장할 수 있습니다.

## English summary

A small code-execution service for in-browser coding exercises (Kotlin, Spring WebFlux, Spring for GraphQL, MongoDB).
Each run executes in a fresh Docker container with no network, memory/CPU/PID limits, a read-only root filesystem and
an unprivileged user; on timeout the container itself is killed. Results are classified (compile error, runtime error,
timeout, memory exceeded, output limit) and tracebacks keep the learner's line numbers. Runs are idempotent per client
request ID (the code executes exactly once even under concurrent duplicates), concurrency is capped with fast rejection,
blocking work runs off the event loop, and the learner's last code is saved so they can resume later.
Isolation is verified by tests that run in CI against real Docker.
