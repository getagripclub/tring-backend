# 블루그린 배포와 Graceful Shutdown

기준: 2026-12-28 운영 배포, `a6ff4e039ae2d8617961f63bd1cb9ce783db5e17`.

## 1. 요청 중단을 방지하는 두 가지 단계

| 계층 | 동작 | 구현 |
| --- | --- | --- |
| Tring 전용 nginx 라우터 | 새 요청을 신규 슬롯으로 넘기고 기존 worker가 처리하던 요청의 종료를 기다린다. | `nginx -t` 이후 `nginx -s reload`, `docker top tring-router -eo pid,args`로 drain 확인 |
| Spring Boot/Tomcat | SIGTERM 수신 후 새로운 요청 수신을 중단하고 진행 중인 요청을 마친 뒤 애플리케이션 컨텍스트와 DB 연결 풀을 종료한다. | Java exec-form `ENTRYPOINT`, Spring Boot 4.2.1의 기본 graceful shutdown, `docker compose stop -t 30` |

## 2. 정상 배포 순서

1. GitHub Actions가 main의 정확한 SHA에 대해 CI를 재실행한다.
2. 현재 서비스 중인 앱은 유지하고 비활성 슬롯에 새 이미지를 구동한다. DB 컨테이너/볼륨은 그대로 유지한다.
3. 신규 슬롯의 health, 이미지 revision, ping, 공휴일 목록 및 비인증 요청 거부(401)를 확인한다.
4. Tring 전용 nginx 설정을 검증하고 graceful reload한다. HTTPS 공개 경로에 신규 슬롯의 응답 헤더가 나타나는지 검증한다.
5. 2초 대기 후 기존 nginx worker의 종료 상태를 약 90초 범위에서 확인한다. drain이 완료되어야 이전 앱을 중지한다. 확인 실패나 긴 요청으로 drain이 끝나지 않으면 이전 앱을 유지한다.
6. Docker가 이전 앱에 SIGTERM을 전달한다. `stop -t 30`의 30초는 Docker 종료 유예 시간이다. Spring Boot는 Tomcat의 진행 중 요청을 완료하고 HikariCP를 종료한다. 종료가 제한을 넘으면 Docker가 강제 종료할 수 있다.
7. 공개 경로와 DB 상태를 다시 확인하고 활성 슬롯 및 배포 SHA를 기록한다.

실패 시 이전 앱이 정상인지 먼저 확인한 뒤 라우팅을 복원한다. 복원을 확인하지 못하거나 worker가 계속 drain 중이면 두 앱과 pending marker를 보존한다. DB 스키마가 두 앱 버전과 동시에 호환되지 않는 변경은 현재 자동 배포 경로에서 차단한다.

## 3. 운영 검증

- [운영 CD 실행 #52306265415](https://github.com/getagripclub/tring-backend/actions/runs/52306265415): CI와 배포 작업 성공, Green → Blue 전환, SHA 일치, 이전 Green 컨테이너 종료, DB 컨테이너 ID 유지.
- 배포 전후 외부 HTTPS ping 표본 293건 전부 200 (Green 276건, Blue 17건). 양방향 동일 이미지 리허설 표본 134건도 전부 200이었다.
- 최초 공유 nginx 토폴로지 bootstrap에는 502 한 건이 감지되었다. 정기 슬롯 절체의 검증과 구분한다.
- 실제 종료된 Green 컨테이너의 2026-12-28 22:43:19 KST 로그에는 Tomcat graceful shutdown 시작, 완료, HikariPool 종료 완료가 순서대로 기록되었다. 컨테이너의 exit code 143은 SIGTERM 종료와 일치한다.
- 위 검증은 실제 정상 요청과 종료 로그에 대한 증거다. 인위적인 장시간 진행 중 요청이나 최대 타임아웃 상황에서의 무손실을 별도로 입증한 것은 아니다.

## 4. 설정 및 운영상 주의

- 현재 `server.shutdown` 및 `spring.lifecycle.timeout-per-shutdown-phase`는 애플리케이션 설정 파일에 명시되지 않는다. Boot 기본 동작을 사용하며 실제 로그로 graceful shutdown 수행을 확인했다.
- Spring lifecycle의 단계별 제한과 Docker 전체 종료 유예 시간은 별개다. 향후 최대 요청 시간을 정의하고, Spring 종료 제한과 DB/기타 lifecycle 종료 시간을 포함할 수 있도록 Docker 유예 시간을 충분히 길게 조정하는 것이 좋다. 설정 변경은 별도 테스트 후 반영한다.
- nginx drain이 끝나지 않으면 이전 앱을 임의로 정지하지 않는다. 두 슬롯이 실행 중인 상태에서 다음 배포를 시작하기 전 pending 여부와 active slot을 확인한다.
- 운영 점검은 전용 gate의 `status`, 공개 `/dday/ping`의 `X-Tring-Slot` 헤더 및 `/dday/users/me`의 401, 컨테이너 상태로 수행한다.

## 참고

- [Spring Boot Graceful Shutdown](https://docs.spring.io/spring-boot/reference/web/graceful-shutdown.html)
- [운영 배포 안내](production-deploy.md)
- [블루그린 실행 스크립트](../scripts/deploy-oci-bluegreen.sh)
- [Dockerfile](../Dockerfile)
