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
