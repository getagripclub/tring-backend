# PostgreSQL 운영 앱 배포

GitHub PR의 필수 `build`는 검증만 합니다. 운영 배포는 OCI의 PostgreSQL Compose 디렉터리에서 운영자가 실행합니다. PR이나 공개 GitHub Actions에 운영 자격증명을 주지 않습니다.

1. PR을 병합하고 배포할 `main` 커밋의 전체 SHA를 확인합니다.
2. OCI의 현재 PostgreSQL 배포 디렉터리에서 `bash deploy-postgres-app.sh --check`로 기존 앱과 DB, 비공개 DB 포트, HTTP 응답을 확인합니다.
3. 점검 시간에 `bash deploy-postgres-app.sh --apply <main-commit-sha>`를 실행합니다. 기존 운영 이미지를 남긴 상태로 새 이미지를 빌드한 후, `app`만 갱신합니다. 기존 DB 컨테이너와 볼륨을 재생성·재시작하거나 복원하지 않습니다.
4. 앱이 정상화되지 않으면 이전 앱 이미지로 복귀하고 건강 상태를 확인합니다. DB를 되돌리는 동작은 없습니다. 인증된 로그인·일정 쓰기는 테스트 계정으로 따로 점검합니다.

이 경로는 앱만 안전하게 갈아끼울 수 있는 릴리스 전용입니다. 스키마, 마이그레이션, 런타임 설정, 빌드 입력에 변경이 있으면 중단합니다. 기존 버전과 호환되지 않는 쓰기를 도입하는 릴리스도 이 경로를 사용하지 말고, 백업·전환·복구 조건을 따로 검토합니다. `--apply` 중에는 앱 교체로 잠깐 502가 날 수 있습니다. 복귀가 확인되지 않거나 `.app-deploy-pending`이 있으면 반복 실행하지 말고 먼저 현재 컨테이너와 상태를 확인합니다.

DB 계정 분리는 [별도 전환 절차](database-role-separation.md)를 따릅니다. 기존 H2 Compose나 백업을 운영으로 다시 띄우지 않습니다. 테스트용 `docker compose down -v`도 운영 프로젝트에서는 금지합니다.

## Discord 운영 에러 알림

OCI PostgreSQL 배포 디렉터리의 `app.env`에 `TRING_DISCORD_ERROR_WEBHOOK_URL`을 비밀값으로 설정합니다. 스레드로 보내려면 웹훅 URL에 `?thread_id=<스레드 ID>`를 붙입니다. 값을 Git, 이슈, PR 또는 채팅에 복사하지 않습니다. 키가 없으면 비활성화됩니다. 앱을 갱신할 때 적용되며 DB 변경은 없습니다.

알림 대상은 앱이 반환한 HTTP 5xx와 정기 공휴일 동기화 실패입니다. 4xx, 운영 프록시에서만 발생하는 502, 프로세스 종료는 감지하지 않습니다. 오류 종류별 5분에 한 번, 고정 메시지만 보내며 URL, 요청 본문, 인증 정보, 예외 상세는 보내지 않습니다. 디스코드 전송 실패는 API나 스케줄러 처리 결과에 영향을 주지 않습니다.

처음 활성화할 때 `app.env`를 접근 권한 0600의 별도 파일로 백업하고, 운영 Compose의 `app`이 기존 `env_file: app.env`를 읽는지 확인합니다. `deploy-postgres-app.sh --check`가 통과하면 키를 추가하고, 검토된 새 main SHA를 기존 배포 절차로 적용합니다. 배포 스크립트의 런타임 변경 차단 조건을 완화하지 않습니다. 이전 릴리스부터 런타임 설정 차이가 있으면 별도 검토 후에 배포합니다. 배포 실패 시 스크립트의 앱 이미지 복귀 결과를 확인하고, 백업에서 `app.env`를 복원한 뒤 필요하면 `docker compose -f compose.yaml up -d --no-deps --no-build app`로 앱만 갱신합니다. DB는 재시작하지 않습니다.

## GitHub Actions OCI 자동 배포

- `main` push (또는 main에서 수동 실행)만 `Deploy backend to OCI`를 시작한다. PR CI와 배포를 분리하고 같은 전체 CI를 main SHA에서 다시 통과시킨 뒤에만 배포한다. 배포는 직렬화하며 실행 중인 배포는 취소하지 않는다. 오래된 대기 실행은 최신 main을 덮어쓰지 않는다.

- main push는 verify 후 exact before/target commit diff를 분류한다. 보호 schema/runtime 경로 변경이 포함되면 operator-required 요약을 기록하고 SSH deploy job을 건너뛴다. 이 경우 workflow의 성공은 verify 성공만 의미하며 운영 배포 성공이 아니다. 운영 자동 배포 성공은 deploy job의 실제 성공과 활성 revision/API를 함께 확인한다.
- 일반 변경의 수동 재실행(workflow_dispatch)은 base_sha 입력에 배포 상태로 확인한 이전 main SHA를 제공한다. full-history에서 target의 조상이 아닌 값이나 누락·동일 SHA는 fail-closed 처리한다. 이미 해당 target이 운영에 있으면 status/health를 확인하며 다시 적용하지 않는다. 누적 미배포 보호 변경은 자동 CD 분류를 통과하더라도 호스트 Guard가 막는다. 보호 변경 재시도는 일반 수동 deploy가 아니라 별도 승인된 operator migration 절차만 사용한다.

- `tring-production` GitHub Environment는 main 브랜치만 허용한다. 시크릿: `TRING_DEPLOY_SSH_KEY`, `TRING_DEPLOY_KNOWN_HOSTS`. 환경 변수: `TRING_DEPLOY_HOST`, `TRING_DEPLOY_USER`. 키는 전용 계정용으로 생성하며 기존 운영 SSH 키를 저장하지 않는다. 호스트 키는 사전에 검증한 공개키로 고정한다. DB, JWT, 암호화 키는 OCI에만 유지한다.
- OCI의 `tring-deploy`는 Docker/Sudo 관리자 그룹에 포함하지 않고, authorized_keys의 `restrict,command=...`로 쉘·포워딩·PTY를 차단한다. 운영자가 검토하여 설치한 root 소유 게이트/runner만 호출하고, runner는 `status` 또는 정확히 40자리 SHA를 받은 경우에만 고정된 배포 스크립트를 실행한다. 운영 스크립트는 저장소에서 내려받은 임의의 쉘 파일을 호스트에서 실행하지 않는다. 경로와 sudoers는 운영자가 별도 검토한다.
- `scripts/deploy-oci-release.sh`는 기존 운영 컨테이너와 스키마를 확인하며, main 최신 SHA를 빌드한다. DB 컨테이너/볼륨은 유지하고 앱만 교체한다. 새 앱의 HTTP 및 인증 거부 상태가 정상일 때만 릴리스 마커를 갱신한다. 실패 시 이전 앱을 복원하고 DB는 자동 복구하지 않는다.
- V12는 기존 V11 INSERT와 호환되는 검토된 예외다. 해당 SQL 및 pg_cron SQL 해시가 일치할 때에만 기존 OCI에서 암호화 백업·무결성 검증 후 분리된 Flyway 계정으로 적용하며, 새 앱 정상화 후 03:35 정리 cron을 등록한다. 임의의 후속 스키마 변경, DB 이미지/권한 변경은 안전을 위해 자동 배포를 거부하고 호환성·백업·이관 계획을 먼저 검토한다. 마이그레이션 오류 뒤에는 pending 마커를 남겨 반복 적용하지 않는다. 이전 앱 복원 시 신규 기기 정리 작업은 비활성화한다. 새 스키마가 이전 코드와 호환되지 않는 경우 별도 단계 배포를 진행한다.
- 앱 교체는 현재 단일 운영 앱 컨테이너 구조에서 수행하므로 잠시 502가 발생할 수 있다. DB 컨테이너 재시작·볼륨 삭제는 하지 않는다. 운영 스크립트 정책 변경 시 root 소유 설치본도 별도로 업데이트한다.

## 무중단 blue-green 운영 전환

V12 최초 자동 배포 이후부터 두 앱 슬롯(`app`, `app-green`)에 동일한 runtime 계정·환경 및 DB 네트워크를 적용한다. 배포 전용 게이트는 그대로 유지하고 호스트에 `ACTIVE_RELEASE`를 만들면 root 소유 runner가 blue-green 스크립트를 선택한다. 기존 공유 nginx의 Tring 경로만 전용 라우터로 연결한다. 라우터는 기존 API prefix와 인증 헤더를 바꾸지 않고 활성 슬롯으로 전달한다. 라우터가 추가하는 비민감 슬롯 헤더로 로컬 및 공개 API의 실제 경로를 확인한다.

배포는 (1) main CI 및 정확 SHA 확인, (2) 비활성 앱 준비·헬스체크, (3) 라우터 설정 검증 및 graceful reload, (4) 공개 ping 및 비인증 요청 거부 검증, (5) 이전 worker drain 후 이전 앱 중지 순서다. 기존 앱은 후보가 건강하다고 확인될 때까지 그대로 서비스한다. drain이 길어지면 기존 앱을 유지해 진행 중인 요청을 강제로 절단하지 않는다. 실패 시 이전 슬롯을 확인·복원하며 확실하지 않으면 pending 마커와 두 슬롯을 유지한다. 공유 PostgreSQL 볼륨·컨테이너는 교체하지 않는다. 동시 앱 버전과 호환되지 않는 DB migration은 자동 적용하지 않고 별도 이관 계획을 검토한다. 자정 공휴일 API 동기화 시간대에는 일시적으로 겹쳐 실행되는 앱의 중복 호출을 피하도록 슬롯 시작을 대기한다.

- 최초 라우터 전환은 `TRING_DEPLOY_SHARED_BASE`에 실제 공유 nginx 외부 경로(예: `http://<OCI-public-ip>/dday`)를 지정해야 한다. localhost는 다른 경로로 응답할 수 있으므로 슬롯 헤더 검증에 사용하지 않는다. HTTPS 공개 경로와 직접 라우터 검증은 유지한다. 최초 nginx 전환은 일시적인 502가 발생할 수 있으므로 정기 배포의 무중단 검증과 구분한다.
- 초기 전환 실패 시 이전 공개 경로, 앱·DB 상태와 nginx worker drain이 검증된 경우에만 중지된 `tring-router`를 정리하고 라우터 설정을 별도 rollback 디렉터리로 보존한다. pending marker 또는 불확실한 복원 상태가 있으면 재실행하지 않는다.
- 초기 전환과 리허설은 자동 배포 runner와 동일한 `ubuntu` 운영 계정으로 수행한다. 전체 스크립트를 root로 실행하면 release marker와 compose 파일의 권한이 달라질 수 있다. 공유 nginx 설정 갱신에만 sudo를 사용한다.

- 요청 drain, Spring Boot SIGTERM 종료 및 실제 운영 로그 근거: [블루그린 배포와 Graceful Shutdown](graceful-shutdown.md).
