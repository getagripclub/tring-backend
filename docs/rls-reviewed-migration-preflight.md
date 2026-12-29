# RLS V13/V14 운영자 전용 승인·백업·복원 절차 (검토 초안)

아직 운영에 설치·실행되지 않았다. 이 문서는 운영 백업 생성/복원, 데이터 전송, RLS 활성화 또는 권한 변경을 승인하지 않는다. V12 운영 DB와 1단계 이미지의 실제 배포 성공을 전제로 한다.

## 1. 읽기 전용 현재 상태 및 승인 요구사항

- 1단계 #76은 CI 및 자동 배포 성공, Green→Blue, DB unchanged를 확인했다. 운영 public RLS relation 0, policy 0, tring_app의 app_user 직접 DELETE=false. 실제 운영 계정으로 탈퇴를 실행하지 않았다.
- 기존 OCI 백업 메타데이터만 확인했다. 백업과 키는 분리된 제한 권한 디렉터리에 있으나 현재 같은 OCI 호스트의 파일시스템이다. 암호화된 마이그레이션 백업의 체크섬 목록은 확인했다. Tring 정기 백업 예약의 동작은 확인하지 못했다. 전송/복제/NAS 상태, 보존 기간, RPO/RTO 및 실제 운영 덤프 복원 증거는 확인하지 못했다.
- 기존 별도 저장소 설계에 비추어 NAS 또는 별도 장애 도메인 복원본 확인이 권장된다. 동일 호스트에만 백업·키가 있으면 호스트/디스크 손실에 취약하다. 별도 보관 검증 없이 진행하려면 명시적 위험 수용과 허용 가능한 RPO/RTO를 사용자/운영자가 결정해야 한다. 이 의사결정과 fresh 백업 실제 복원 검증 없이 RLS를 켜지 않는다.
- 승인할 검토 SHA(최신 main CI 성공), 현재 운영 정확한 phase1 SHA, V13/V14 해시, 전체 diff 경로, 역할/백업 상태를 확인한다. SSH gate는 변경하지 않고 일반 --apply는 schema/runtime diff를 계속 거부한다. Main CI verify가 통과한 뒤 full checkout의 before/target diff에 보호 경로 변경이 있으면 classify job은 operator-required를 기록하고 deploy SSH job을 명시적으로 건너뛴다. 이때 workflow 성공은 배포 성공이 아니며 job summary가 미배포를 명시한다. base SHA 누락/불일치/비조상은 fail-closed로 실패하며 SSH를 호출하지 않는다. 수동 workflow_dispatch는 검토한 이전 main SHA를 명시 입력해야 하고 같은 분류를 적용한다. 일반 변경의 자동 배포와 host의 누적 diff 검사는 유지한다.

## 2. 승인 전 fresh same-host 백업 및 격리 복구 리허설

다음은 별도 승인받은 운영자 작업이며, 실제 데이터 내용을 출력하거나 외부 전송하지 않는다. 라이브 DB에 DML/DDL, 재시작, 설정 변경은 하지 않는다. 같은 호스트의 CPU/메모리/디스크 여유를 사전에 확인하고 승인된 저부하 시간대에서만 실행한다. dump의 ACCESS SHARE lock/IO 영향을 제한하려면 5초 lock wait 제한, 모니터링과 중단 기준을 둔다.

1. 기존 root-owned 설정의 backup/keys 경로와 migration/env 파일 존재·권한만 확인한다. 키 값, 토큰, role 비밀번호 hash, 실제 행 내용을 읽어 표시하거나 로그에 쓰지 않는다. 활성 앱 환경에서 TRING_DDAY_KEYRING이 존재하고 비어 있지 않은지 boolean으로 확인한다; key ID/버전 메타데이터만 확인 가능한 경우 기록하고 실제 키는 안전한 별도 경로의 백업으로 보존한다. 기존 config tar는 암호화하며 강한 새 백업 키를 별도 0600 파일로 생성한다. 키를 stdout에 출력하지 않는다.
2. DB 컨테이너와 버전, owner/runtime roles, backfill=false, legacy format=0 여부를 read-only 메타데이터/aggregate로 확인한다. 전용 backup ID는 rls-preflight-YYYYMMDDTHHMMSSZ-<current SHA prefix 12>이다. 기존 디렉터리를 덮어쓰지 않는다. 디렉터리 0700, 파일/key 0600. 백업 디렉터리/키 경로는 root-owned 설정에서만 가져오며 CI 입력으로 임의 경로를 받지 않는다.
3. owner/admin read-only connection에서 BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY, SELECT pg_export_snapshot()으로 consistent snapshot을 만들고 연결을 유지한다. 같은 snapshot으로 각 app_user/dday/social_account/device/account_device/login_session/login_log/refresh_token/holiday/admin_alert 등 테이블 총행수와 D-Day name_format 별 건수, 소유자별 개수의 정렬 분포(사용자 UUID 자체 제외), Flyway 성공 version/checksum, schema/PK/FK/index/owner, role flags, 권한 및 row-security policy를 정규화한 JSON을 생성한다. 실제 이름/제목/이메일/UUID/토큰 및 row 내용을 출력하지 않는다. JSON은 제한된 파일에 저장하거나 메모리 내 hash만 산출한다.
4. 같은 snapshot ID로 pg_dump -Fc --snapshot=<exported-id> --lock-wait-timeout=5s를 실행하고 스트림을 즉시 GPG symmetric AES256 암호화한다. pg_dumpall --roles-only 및 필요한 compose/app.env/pg-admin.env/리비전 설정도 각각 암호화한다. 원본 live row dump plaintext 파일을 만들지 않는다. pg_dump가 끝나면 snapshot 트랜잭션을 종료한다. SHA256SUMS를 고정 파일 목록에서 생성·검증하고 decrypt stream의 pg_restore -l로 아카이브 구조만 확인한다.
5. 화면/네트워크에 민감 내용이 노출되지 않도록 임시 Docker 컨테이너(새 이름, 네트워크 none, publish 없음, live 데이터 볼륨 미연결, 리소스 상한), PostgreSQL 및 pg_cron 버전 동일, 별도 tmpfs/암호화 test volume만 사용한다. 고유 bootstrap 관리자 역할로 시작하고 PostgreSQL cron 실행을 비활성화한다(해당 image에서 지원하는 cron.launch_active_jobs=off를 SHOW로 확인하고 미지원/비활성 불확실 시 중지). 운영 role 정의는 격리 환경에만 decrypt stream으로 psql -v ON_ERROR_STOP=1 복원한다. 운영 암호/role hash를 출력하지 않는다. 원래 DB 소유자·ACL의 별도 DB를 만든 후 pg_restore --exit-on-error로 복원한다. 운영 DB 주소나 운영 OAuth/JWT/Discord 환경을 복구 컨테이너에 주지 않는다.
6. 복원 DB에서 original migration owner로 같은 정규화 aggregate/query 실행, 원본 snapshot의 canonical JSON hash와 동일 여부를 비교한다. RLS/schema/policy/ACL/role flags/Flyway 및 데이터 건수와 형식별 건수가 일치해야 한다. keyring availability는 존재 여부만 기록하고 실제 데이터를 decrypt해 출력하지 않는다. RLS 활성 후 테스트 rehearsal은 별도 합성 fixture와 가짜 key/JWT로만 수행한다. dump/role/config archive SHA-256 및 aggregate digest, 복원 완료 UTC, elapsed seconds, 결과 및 NAS 또는 명시적 위험 수용 여부를 운영자에게 기록한다. test container와 임시 복원 volume은 식별자를 확인한 후 정리한다. 백업/키는 승인된 보존 정책에 따라 관리한다.
7. 합성 fixture에서는 로컬 PG17의 제한 role pg_dump가 RLS 때문에 실패하고 non-superuser owner dump/empty DB restore가 성공함을 이미 검증했다. 이는 운영 dump 복원 대체물이 아니다. 실제 packaged phase2 migrate-db로 V14 격리 DB를 만들고 제한 role의 verify-db-runtime.sql 및 실제 phase1/phase2 JAR startup/인증·own CRUD/month/foreign 404·권한 검증을 수행한다. 이 검증도 운영 데이터 접근이나 변경은 아니었다.

## 3. root-owned reviewed manifest와 실행

- 검토된 runner/helper/validator를 별도 리뷰 및 CI 후 root-owned 설치하는 계획이다. 현재 운영 runner는 이 기능이 없으므로 기존 --apply, --rehearse, --migrate-db를 조합해 Guard를 우회하지 않는다.
- root 전용 /etc/tring-deploy-approved(0700) 아래 <target SHA>.json(0600, root owner, regular non-symlink)만 읽도록 제안했다. 예시는 아래이며 모든 값은 실제 승인 증거에서 입력해야 한다. CI가 제공한 임의 파일 경로나 hash를 믿지 않고 root 운영자 manifest와 정확히 비교한다.

    {
      "current": "<40 lowercase hex phase1 SHA>",
      "target": "<40 lowercase hex approved CI main SHA>",
      "standby": "<40 lowercase hex separately reviewed RLS-compatible standby SHA>",
      "ci_run": "<numeric successful CI run>",
      "changed_paths": ["<exact complete git diff path list>"],
      "sql_sha256": {
        "src/main/resources/db/migration/V13__app_user_withdrawal_rls.sql": "<64 lowercase hex>",
        "src/main/resources/db/migration/V14__dday_row_level_security.sql": "<64 lowercase hex>"
      },
      "restore_evidence": {
        "backup_id": "rls-preflight-<UTC timestamp>-<12 hex>",
        "archive_sha256": "<verified encrypted dump SHA-256>",
        "aggregate_sha256": "<matching canonical aggregate SHA-256>",
        "restored_at_utc": "YYYY-MM-DDTHH:MM:SSZ",
        "keyring_present": true,
        "offsite_status": "verified or explicit-risk-accepted"
      }
    }

- manifest 검증은 현재→목표 및 정확한 standby SHA(둘 다 #76 phase1 이후 호환 조상), exact path set, 정확히 2개 SQL과 DatabaseMigration 변경만 guarded 경로에 허용하며 그 밖의 runtime/schema 변경을 거부한다. CI 성공 및 restore는 운영자 승인 증거이며 restore 완료 UTC는 2시간 이내만 허용한다. backup ID는 고정 디렉터리 내부이며 암호화 아카이브 hash 및 aggregate digest 파일과 일치해야 한다.
- 자동 --apply와 SSH gate 권한은 그대로 유지한다. 신규 --apply-reviewed-rls <target SHA>는 운영자가 직접 root에서만 호출하며 정적 host 설정을 사용한다. normal deployment account는 호출할 수 없다. 동일 lock, pending marker, 양 슬롯별 승인 SHA 및 phase1 호환 조상, V12/role/legacy/backfill 및 공개 상태를 확인한다. 단계 2의 검증된 복구 아카이브와 별개로 변경 직전 추가 안전 dump를 생성 및 hash/archive verify한다. 장시간 지연이 있으면 새 preflight가 필요하다.
- backup과 모든 preflight 후, pending marker 기록 및 root manifest를 <target>.used.json으로 이동해 1회 소모한 뒤에만 현재 검토 이미지의 --migrate-db를 restricted migration role로 실행한다. V14/owner/role/app_user command policies/column grant/dday policy metadata를 재확인한다. 활성 phase1 슬롯은 RLS 자체와 호환되지만 탈퇴 UUID 바인딩이 없어 DELETE 0행으로 실패하므로 새 phase2 후보가 healthy일 때만 router를 전환한다.
- migration 시작 전 실패는 live DB에 영향 없음. 불완전 backup/key는 삭제하지 말고 INCOMPLETE 표시 후 운영자가 확인한다. manifest 소모 전에는 새로운 backup/preflight 승인으로 재시도 가능하다. pending 또는 used manifest가 생성된 뒤에는 자동 재시도하지 않고 운영자 조사·승인한 forward recovery를 따른다. 실패하더라도 RLS를 끄거나 RLS 없는 broad DELETE/BYPASSRLS를 부여하지 않는다. phase1으로 route 복구할 경우 일정은 동작하지만 탈퇴 DELETE는 0행으로 실패한다. 이전 Apple 설정이 활성인 경우 기존 수행 순서가 DB 실패 전 제공자 revoke를 호출할 수 있으므로 탈퇴가 안전하게 차단되었다고 단정하지 않는다. phase2 이미지로 forward recovery를 우선하고 별도 방법/승인 없이 경로를 변경하지 않는다. 운영 DB 자동 restore나 기존 marker 속이기는 금지한다.
