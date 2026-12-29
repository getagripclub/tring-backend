# Tring RLS 도입 시 암호화 이관·백업·복구 계획

상태: 1단계 애플리케이션 컨텍스트 구현/격리 테스트용, 2단계 운영 RLS 활성화는 별도 검토·승인 대상. RLS, 역할 분리, 별도 작업 프로세스가 운영에 구현·적용되었다는 의미가 아니다. 운영 접근 권한, 실제 DB 버전, 백업 주기·보존 기간, 목표 RPO/RTO는 배포 전에 별도로 확인한다. 이 문서는 운영 변경을 승인하지 않는다.

## 1. 적용 원칙과 현재 구현

- 현재 `dday`는 디데이 도메인 테이블이다. V8은 제목만 서버 측 AES-256-GCM으로 암호화하며 `name_format=0`은 기존 평문, `1`은 암호문이다. API는 HTTPS로 기존 JSON을 주고받는다. E2EE가 아니므로 서버 권한을 가진 사람의 의도적인 복호화를 방지하지는 못한다.
- 기존 서비스·저장소의 소유권 검증(`WHERE user_id = ...`)을 유지한다. RLS는 누락된 조회 조건에 대한 추가 방어선이지 인증 필터나 SQL 인젝션 방어를 대체하지 않는다.
- 최초에는 일정 테이블과 app_user의 삭제 경계에만 적용한다. 회원 SELECT/INSERT/UPDATE는 기존 인증 흐름을 위해 별도 명시 정책을 사용한다. 태그·반복 관계 테이블을 도입할 때는 모든 소유권 경로를 별도로 검증한다. 달력 VIEW를 도입하면 `security_invoker=true`로 호출자 기준 정책을 적용하며, 공휴일은 개인 일정과 구분한다. 개인별 데이터 전체를 포함한 materialized view는 원본 테이블의 RLS 보호가 자동으로 이어진다고 가정하지 않는다.
- 이미 적용된 Flyway V1~V8은 수정하지 않는다. RLS 정책과 역할 변경은 검토된 후속 릴리스로 진행한다.

## 2. 인증 정보와 DB 권한의 전달

검증된 JWT → SecurityContext의 사용자 UUID → 서비스의 인증 사용자 확인 → 트랜잭션 시작 후 동일한 JDBC 커넥션에 `set_config('app.user_id', :userId, true)` → 소유권 WHERE 조건 + RLS → 필요한 경우에만 복호화 → 커밋/롤백.

- 사용자 UUID는 검증된 인증 주체에서만 추출한다. 요청 본문·쿼리·헤더의 임의 사용자 ID를 사용하지 않는다. DB 정책에 JWT 원문을 전달하거나 저장하지 않는다.
- `set_config`의 세 번째 인자는 반드시 `true`(transaction-local)로 둔다. 별도 커넥션에서 설정하거나 autocommit으로 설정한 뒤 다른 트랜잭션에서 읽으면 RLS가 사용자 ID를 찾지 못한다. `REQUIRES_NEW` 등 새로운 트랜잭션에서도 다시 설정해야 한다. 커넥션 풀에 사용자 상태를 지속시키지 않는다.
- 예시 정책 조건: `user_id = NULLIF(current_setting('app.user_id', true), '')::uuid`. `USING`은 기존 행, `WITH CHECK`는 새 행의 소유권을 검증한다. 설정이 없거나 비어 있으면 비교가 TRUE가 되지 않는다. 사용 권한을 확인할 수 없으면 기본적으로 거부한다.
- 사용자 인증이 없거나 무효라면 HTTP 401. 다른 사용자의 일정에 접근하면 기존 API의 정보 비노출 정책(404 등)을 유지한다. 인증은 유효한데 서버가 DB 컨텍스트를 초기화하지 못한 경우 내부 오류로 처리하고, 로그에는 원문·UUID·JWT가 아닌 고정 오류 유형만 기록한다. 빈 목록으로 조용히 처리하여 구성 오류를 숨기지 않는다.
- 커스텀 DB 설정값은 그 자체가 인증 수단이 아니다. 임의 SQL을 실행할 수 있는 공격자는 세션 설정을 바꿀 수 있으므로 바인딩 파라미터, DB 외부 접근 제한, 최소 권한이 필요하다.

## 3. DB 역할 분리

아래 이름은 설계 예시이며 실제 계정 생성은 별도 승인 및 검증 후 진행한다.

| 역할 | 허용 범위 | 제한 |
| --- | --- | --- |
| `tring_app` | HTTP API의 필요한 테이블 CRUD, RLS 적용 | 비소유자, NOSUPERUSER, NOBYPASSRLS, DDL·TRUNCATE·역할 변경 권한 없음 |
| `tring_schema_owner` | 테이블·정책 소유 | NOLOGIN, 앱에 멤버십/SET ROLE 경로 부여 금지 |
| `tring_migrator` | 리뷰된 Flyway/스키마 변경 | 배포 단계에만 접근, HTTP 프로세스에 비밀값 전달 금지 |
| `tring_crypto_worker` | 암호화 이관에 필요한 제한된 조회/변경 | 별도 작업 프로세스, 기간 제한 자격증명, 일반 API에서 사용 금지 |
| `tring_backup` / 복구 운영자 | 완전한 백업에 필요한 전체 읽기 / 승인된 격리 복구 | 읽기·복구 역할 분리, 일반 앱에 권한 부여 금지 |

주의: PostgreSQL 슈퍼유저 및 BYPASSRLS 역할은 RLS를 우회한다. 테이블 소유자도 통상 우회하며 FORCE ROW LEVEL SECURITY는 소유자에게 정책을 적용하지만, 소유자가 정책을 변경할 권한까지 없애지는 않는다. RLS와 무관한 DDL/TRUNCATE를 앱에 주지 않는다.

Docker 공식 PostgreSQL 이미지에서는 빈 데이터 디렉터리 초기화 시 `POSTGRES_USER`가 슈퍼유저가 된다. 기존 Compose/이미지와 실제 운영 역할을 구분하여 확인하고, 환경변수 이름을 변경하는 것만으로 기존 DB 역할이나 소유권이 바뀐다고 가정하지 않는다. `pg_roles`, 테이블 소유자 및 ACL, 역할 멤버십, `pg_policies`를 운영에 읽기 전용으로 점검한다. 앱 역할 자체 및 상속·SET ROLE 가능한 역할을 모두 확인한다. Flyway는 앱 역할 대신 별도 마이그레이션 단계/연결로 실행한다.

## 4. 암호화 이관 순서

기본 방향: 가능하면 **V8 암호화 이관을 완료하고 검증한 뒤 RLS를 활성화**한다. 기존 암호화/복구 계약은 [D-Day title storage encryption](dday-name-encryption.md)을 따른다.

1. 승인된 점검 시간에 현재 Flyway 버전, PostgreSQL 패치 버전, 모든 읽기/쓰기 인스턴스, 기존 데이터의 형식별 개수, 백업 복구 가능성을 확인한다. 누락·변조된 키가 없는지 격리 복구에서 검증한다.
2. DB와 keyring을 독립적으로 보호해 백업한다. `TRING_DDAY_KEYRING`의 기존 키 ID 및 키 자료는 유지하고, 백업에 의존하는 모든 버전을 기록한다. 실제 값은 Git·CI·로그·이슈에 넣지 않는다.
3. V8 호환 코드로 전환하기 전에 기존 바이너리의 읽기/쓰기를 중단한다. 정상 사용자의 기존/신규 제목을 읽을 수 있는지 검증 후 승인된 시점에 backfill을 활성화한다.
4. 기존 worker는 100건씩 잠그고(`FOR UPDATE SKIP LOCKED`), 암호화·복호화 결과 일치 검증 후 형식을 변경한다. 실패하면 해당 배치 전체 롤백. 건수·소요 시간·실패 유형만 기록한다. 완료 조건은 전체 권한이 있는 승인된 점검 역할에서 `name_format=0` 행이 0건이고, 대표 CRUD/복구 검증이 통과하는 것이다. 앱 역할이 볼 수 있는 0건을 전체 완료로 간주하지 않는다. 완료 후 flag를 끈다.
5. **RLS 이후에 이관/재암호화가 필요하다면:** 기존 HTTP 프로세스의 스케줄러를 그대로 사용하지 않는다. 사용자 ID 없이 여러 소유자의 행에 접근해야 하기 때문이다. 별도 작업 프로세스와 전용 작업 역할을 검토한다. 가능한 권한은 필요한 테이블·열·대상 형식 읽기와 암호문/형식 갱신으로 좁히고, 별도 정책이 기존 행과 새 행에 적용되는 것을 실제 PostgreSQL에서 시험한다. 일반 앱 역할과 작업 역할을 공유하지 않고, 작업 종료 시 로그인 권한/자격증명을 폐기한다. 테이블 전체에 RLS를 끄거나 임의 사용자 ID를 위조하는 방식은 금지한다. 별도 worker 설계가 검증되기 전에는 RLS 이후 기존 backfill flag 활성화를 허용하지 않는다.
6. 키 교체 시 기존 문서의 reader-first → primary 전환 절차를 유지한다. 자동 교체 스케줄과 기존 암호문의 재암호화 작업은 별도 개발 사항이다. 복구 가능한 백업/WAL 및 현재 행에 필요한 모든 이전 키를 검증하기 전에는 폐기하지 않는다.

## 5. 전체 백업과 복구

- 일반 앱의 RLS 제한 계정으로 전체 백업을 실행하지 않는다. `pg_dump`는 기본적으로 모든 행이 포함되도록 `row_security=off`를 요청하며 우회 권한이 없는 역할에서는 오류가 발생할 수 있다. `--enable-row-security`는 접근 가능한 일부 행만 덤프할 수 있으므로 전체 복구용 백업에서 사용하지 않는다. 이는 숨은 행을 누락한 채 성공한 백업을 방지하기 위한 것이다.
- 승인된 백업 전용 역할을 별도 프로세스에서 사용한다. 전체 행을 읽기 위한 권한과 실제 필요한 테이블 읽기 권한을 최소 범위로 부여한다. 필요한 경우에만 BYPASSRLS가 있는 백업 역할을 부여하며 해당 role이 다른 DB/테이블의 데이터나 앱 경로에 접근하지 못하도록 제한한다. 복구 역할은 별도이고 복구 대상에서만 필요한 DDL/DML 권한을 가진다. 일반 앱에 백업/복구 자격증명을 저장하지 않는다.
- `pg_dump`의 consistent snapshot을 사용하며 덤프 검증에 필요한 전체 건수/형식별 건수는 같은 스냅샷 또는 쓰기가 정지된 확인 시점으로 비교한다. 스키마, Flyway 이력, RLS 정책, 소유권, 역할/ACL을 복원할 수 있도록 별도 역할 정의/설정을 안전하게 기록한다. 전체 역할 정의 백업은 비밀번호 해시 등 민감정보를 포함할 수 있으므로 별도 보호한다.
- 모든 DB 덤프, NAS 복제본, WAL 및 이전 H2 파일은 민감 데이터로 취급한다. AES-GCM 저장 여부와 무관하게 원문 레거시 행, 이메일, 토큰 관련 상태, 메타데이터가 남을 수 있다. 백업은 저장·전송 시 암호화하고 키 백업과 접근 경로를 분리한다. 백업 암호화 키와 앱 필드 암호화 키도 구분한다. 보존 기간·자동 삭제·복구 가능 기간은 운영 전 결정한다.
- 복구는 별도 빈 DB에서만 리허설한다. 백업 무결성 확인 → 권한/역할 준비 → `pg_restore --exit-on-error` → Flyway validate 및 정책/권한 확인 → 복원된 제목을 해당 키 버전으로 검증 → 다른 사용자 접근 거부 확인 → HTTP CRUD 테스트 → 복구 시간과 복구 가능 시점 기록. 테스트에는 운영 OAuth·JWT·Discord를 연결하지 않는다. 복구한 실제 사용자 데이터는 필요 최소 권한으로만 접근하며 출력하지 않는다.
- 실제 운영 쓰기가 발생한 뒤에는 옛 DB나 덤프를 자동으로 덮어쓰지 않는다. 장애 시 쓰기 동결, 현재 상태와 백업 보존, 누락 가능 데이터 확인, 호환 버전 및 키 유지 후 사전 검토된 forward recovery/복구 절차를 진행한다. [기존 이관 리허설](database-cutover-rehearsal.md)과 [배포 보호 절차](production-deploy.md)를 유지한다.

## 6. 테스트 체크리스트 (운영 적용 조건)

JWT 테스트와 DB 정책 직접 테스트가 모두 필요하다. 운영 서명키와 독립된 일회성 테스트 JWT 서명키, 임시 PostgreSQL, 합성 사용자 A/B와 일정만 사용한다. 운영에 해당 키를 배포하지 않고 테스트 프로필·토큰 발급 도구는 배포 JAR에서 제외한다. 테스트 토큰은 짧은 TTL, 별도 서명키로 생성하고 기록/공유하지 않으며 테스트 종료 후 폐기한다. 복원된 운영 DB라면 새 테스트 서명키만 허용하고 실제 OAuth 통신 및 기존 세션을 재사용하지 않도록 격리한다.

| 테스트 | 기대 결과 |
| --- | --- |
| A/B 정상 JWT로 CRUD 및 월별 조회 | 자신의 일정만 정상 처리, 공휴일 동작 유지 |
| JWT 없음·만료·서명 오류·다른 서명키를 사용하는 격리 검증기로 테스트 JWT 전달 | 401, DB 작업 없음, 다른 서명키로 검증 실패 |
| 유효 JWT인데 DB 사용자 컨텍스트 초기화 누락 | 앱 fail closed; DB 직접 SELECT 0건, 변경 0건, 새 행 등록 거부 |
| 동일 풀/물리 커넥션에서 A → B → 무인증, 정상 커밋·롤백·예외·새 트랜잭션 | 이전 사용자의 설정이 남지 않음; 권한 혼선 없음 |
| 앱 역할로 사용자 조건 없이 직접 SELECT/UPDATE/DELETE, 다른 소유자로 INSERT/UPDATE | RLS가 다른 행 접근 차단; 소유권 변경 불가 |
| 앱 역할로 테이블 소유자·슈퍼유저·BYPASSRLS·DDL 접근 시도 | 우회·권한 변경·TRUNCATE 모두 불가 |
| 암호화 이관 worker와 앱 동시 쓰기·재시작·실패 배치 | 데이터 손실/중복 이관 없음, 승인된 작업 역할만 필요한 행에 접근 가능 |
| RLS 활성 상태에서 전체 백업 및 빈 DB 복구 | 전체 건수/형식/관계 일치, 누락 감지, 구/신 키 복호화 및 권한 재검증 |
| 향후 캘린더 VIEW/태그/반복 일정 | 정책 호출자 적용, 소유권 포함 및 다른 사용자 행 비노출 |
| 기존 조회 성능 비교 | 동일한 데이터와 부하에서 p95, DB CPU, 실행계획, 인덱스 활용 비교 |

출시 승인 조건: 위 검증을 격리 환경에서 통과, 실제 운영 PostgreSQL 보안 업데이트와 역할/ACL 검증, 백업 및 복구 리허설 완료, keyring 보존 확인, 승인된 유지보수 시간과 롤백 조건 확보. 1단계 애플리케이션 준비 배포와 별개로, 2단계 RLS 활성화·역할 변경·운영 백업 실행은 별도 승인 전까지 하지 않는다.

## 단계별 Blue-Green 적용 및 롤백

### 1단계: 소유자 컨텍스트만 배포

- AuthenticatedDdayScope.bind()는 인증 필터가 검증한 ROLE_USER UUID를 읽고, 실제 Spring JDBC 트랜잭션/동일 DataSource에 연결되어 있을 때만 set_config('app.user_id', :userId, true)를 실행한다. 이미 같은 트랜잭션에 다른 UUID가 설정되어 있으면 처리하지 않는다. 기존 WHERE user_id는 유지된다.
- 전역 트랜잭션 리스너나 HTTP 필터에 넣지 않는다. 인증·공휴일·관리자·backfill 작업에도 불필요한 DB 호출이 생기고 필터의 JDBC 연결과 서비스 트랜잭션의 연결이 다를 수 있다. D-Day 서비스 경계에서 명시적으로 호출하면 목록/상세/쓰기/삭제/월간 일정의 소유권 경계가 드러난다. 월간 일정은 외부 read-only REQUIRED 트랜잭션에 참여하므로 D-Day query 이전에 동일 연결로 실행된다. 사용자 ID를 서비스 간 입력으로 받지 않는다.
- 소유권 연산마다 설정 SQL 1회(사용자 프로필 재조회 없음). 단일 PostgreSQL 연결의 트랜잭션 종료(커밋, 롤백)로 지역 설정은 만료된다. 동일 트랜잭션에 다른 소유자로 바인딩하는 것은 거부한다. 새 트랜잭션에서는 반드시 다시 바인딩한다. 사용자 ID가 설정되었다고 SQL 인젝션이나 임의 SQL 실행에 대한 방어가 되는 것은 아니다.
- 이 단계는 애플리케이션만 변경한다. Flyway 마이그레이션, 운영 Compose/role grant, RLS 정책은 변경하지 않는다. 따라서 구 버전 슬롯과 동시 운영이 가능하고 기존 Blue-Green 가드도 통과한다. 그러나 **RLS는 아직 운영에서 작동하지 않는다.** 실제 운영 활성화 전에 양 슬롯과 즉시 복구 가능한 이미지 모두 1단계 이상을 지원하는지 배포 리비전 및 격리 DB 시험으로 확인한다.

- 격리 통합 테스트의 별도 runtime/migration 역할은 현재 테이블 grant를 재현하고 실제 non-owner 연결에서 정책을 검증한다. 테스트 초기화는 운영 startup 역할 검증과 실제 migration 자격 증명을 실행하는 것이 아니므로 운영 ACL·역할 검증을 대신하지 않는다.
- 로컬 PostgreSQL 17 구조 리허설: 합성 2행 RLS 테이블에서 일반 앱 역할의 기본 pg_dump가 정책 누락 위험 때문에 실패했고, 별도 소유자 역할의 전체 dump 및 빈 DB pg_restore --exit-on-error가 성공했다. 복원 후 2행·RLS·정책·소유권을 확인했고, 앱 역할은 missing context 0행, 사용자 컨텍스트 1행, 커밋 후 0행이었다. 이 리허설에는 실제 운영 백업·암호화 키·복구 시점이 포함되지 않았다.

### 2단계: 회원 탈퇴 및 D-Day RLS 활성화 (별도 승인 후)

V13의 app_user DELETE RLS 및 V14의 다음 D-Day 정책을 별도 신규 Flyway 버전으로 검토한다(최신 main 기준 번호 재확인). 기존 버전 파일의 수정은 금지한다. 운영 역할 명칭은 적용 전에 메타데이터로 재검증한다.

    CREATE POLICY dday_owner ON public.dday
        FOR ALL TO tring_app
        USING (user_id = NULLIF(current_setting('app.user_id', true), '')::uuid)
        WITH CHECK (user_id = NULLIF(current_setting('app.user_id', true), '')::uuid);
    ALTER TABLE public.dday ENABLE ROW LEVEL SECURITY;

- tring_app은 비소유자·NOSUPERUSER·NOBYPASSRLS·NOINHERIT이며 다른 역할의 멤버가 아니어야 한다. 정책 없는 역할에는 기본 거부, missing/empty context는 매칭되지 않는다. 잘못된 UUID는 오류로 fail-closed한다. 마이그레이션 소유자의 별도 작업 경계는 유지하므로 FORCE RLS는 이 최초 도입 범위에 포함하지 않는다. app_user는 V13의 별도 command 정책만 적용하고 다른 auth/session·holiday·alert 테이블에는 RLS를 확대하지 않는다.
- 앱의 backfill flag는 꺼야 한다. RLS에서 사용자 컨텍스트 없이 해당 서비스가 읽는 건수는 0일 수 있으므로 이를 전체 암호화 완료 증거로 사용하지 않는다. 별도 소유자/백업 경로의 name_format=0 집계로 선행 확인한다.
- 운영 tring_app의 app_user DELETE 권한 부재를 읽기 전용 메타데이터에서 확인했고, 동일 grant의 격리 환경에서 기존 회원 탈퇴 실패를 재현했다. 사용자가 선택한 최종 방향은 runtime에 직접 DELETE 권한을 주고 RLS로 자기 행만 삭제하게 하는 것이다. V13은 app_user에 SELECT USING TRUE, INSERT WITH CHECK TRUE, UPDATE USING/WITH CHECK TRUE 및 별도 DELETE USING (id = NULLIF(current_setting('app.user_id', true), '')::uuid)를 각각 tring_app에 부여한다. FOR ALL 정책은 절대로 추가하지 않는다. PostgreSQL DELETE에서 WHERE/RETURNING 등 읽기까지 수행하면 SELECT 정책도 필요하지만 DELETE 조건은 별도로 적용되므로 SELECT TRUE가 DELETE 소유자 제한을 해제하지 않는다.
- 사용자 UUID가 필요한 탈퇴에서 기존 재인증·활성 세션/소유자 잠금 후 local GUC를 바인딩하고, 서비스의 DELETE WHERE id=:id는 유지한다. Apple의 경우 authorization code를 체크한 뒤 DB scoped DELETE가 1행 완료되었는지 확인하고(미커밋) 제공자 revoke를 호출한다. 제공자 실패는 DB 트랜잭션을 롤백한다. 그러나 제공자 revoke 성공 이후 DB commit 실패 가능성은 남으므로 외부 제공자와 DB 사이의 완전한 원자성을 보장한다고 말하지 않는다. Cascade 행 잠금은 제공자 호출 동안 유지될 수 있어 기존 timeout과 동시성 테스트를 확인한다. missing/empty는 0행, 잘못된 UUID는 오류로 fail-closed, 다른 소유자 DELETE는 0행, WHERE가 누락된 DELETE도 현재 UUID의 1행만 삭제한다. FK cascade는 그대로이며 직접 child DELETE/DDL/TRUNCATE/BYPASSRLS 권한을 추가하지 않는다.
- 기존 OAuth pre-auth 조회·가입·프로필 동기화를 유지하기 때문에 app_user SELECT/INSERT/UPDATE 정책 자체로 읽기·수정을 소유자별 제한하는 것은 아니다. UPDATE 권한은 실제 updateProfile SQL의 email/nickname 열로 좁히고 id/created_at 변경을 금지하여 행 식별자를 바꿔 DELETE 제한을 우회하지 못하게 한다. PostgreSQL SELECT FOR NO KEY UPDATE는 적어도 한 열의 UPDATE 권한으로 기존 세션/로그인 직렬화를 유지한다. 실제 제한 role 테스트로 확인한다.
- 임의 SQL 실행자가 GUC를 변경하면 다른 UUID를 설정할 수 있기 때문에 RLS는 SQL 인젝션/탈취된 runtime DB 자격증명에 대한 완전한 권한 경계가 아니다. 검증된 요청의 소유권 WHERE 누락을 방어하는 추가 계층이다. SECURITY DEFINER 탈퇴 함수는 사용하지 않는다.
- 정책은 리뷰된 마이그레이션·양 슬롯 호환 계획과 함께 적용해야 한다. 현재 Blue-Green 가드는 schema/runtime diff를 의도적으로 거부한다. 일반 자동 CD 실패를 가드 수정/우회·수동 무단 적용으로 해결하지 않는다. 별도 운영 변경 계획으로 검토된 절차를 확정한 후 마이그레이션과 도메인 API 검증을 진행한다.
- 운영 백업의 최신 성공 시간, 별도 저장소·보존 및 실제 빈 DB 복구 성공, 키 보존, RPO/RTO는 1단계 변경만으로 검증된 사실이 아니다. 승인된 전체 백업 역할로 RLS 활성 상태에서 pg_dump와 pg_restore --exit-on-error 리허설을 격리 환경에서 수행한다. DDL/정책/role ACL과 소유자별 건수, 암호화 format, 표본 복호화, 회원 탈퇴 cascade를 확인하고 누락·복원 불일치 시 적용하지 않는다.
- 적용 전: 양 슬롯 호환, 실제 role/ACL, legacy plaintext 0, 백업·복구 확인, 부하·잠금·maintenance window 승인, 테스트용 격리 JWT/합성 사용자만 사용. 적용 후: app_user 4개 및 dday 1개 command 정책과 RLS 활성, 기존 owner WHERE 유지, 공개 ping 및 인증 제외 경로, 격리 A/B 읽기/쓰기/권한 시험, 로그 오류·latency 확인. 운영 실사용 계정을 테스트 목적으로 삭제하지 않는다.
- 롤백: 문제가 생기면 이전 **1단계 이상**의 RLS 호환 슬롯으로 전환한다. RLS 미지원 이미지에는 트래픽을 보내지 않고, 검증된 호환 슬롯이 없다면 영향을 받은 일정을 일시 중지하고 승인된 forward recovery를 수행한다. 원칙적으로 RLS를 끄거나 앱에 BYPASSRLS, 임의 UUID를 부여하지 않는다. 예외적인 정책 변경/스키마 롤백 또는 데이터 복구는 별도 승인 및 새로운 마이그레이션으로만 검토한다. 운영 DB를 자동으로 덮어쓰지 않는다.


### 운영 변경 실행 조건 및 순서 (검토 초안, 승인·실행되지 않음)

1. 1단계 CD 성공과 활성 슬롯 SHA, RLS 미적용(0개), app_user 직접 DELETE 미부여, runtime/소유자 role metadata를 읽기 전용으로 확인한다. 승인된 유지보수 시간 내 같은 1단계 이미지로 반대 슬롯도 검증하고, 정책 도입 전 1단계 이상으로 복구할 수 있는 이미지·구성을 확보한다.
2. 기존 deploy-oci-bluegreen.sh의 Guard는 새 migration과 database 코드 차이를 거부한다. V12 전용 기존 single-slot deploy-oci-release.sh를 편법으로 실행하지 않는다. 이 변경에 한해 **코드 리뷰·CI가 완료된 정확한 목표 SHA, 기존 DB V12 및 현재 활성 리비전, V13/V14 파일 SHA-256, 허용 파일 목록, 별도 migration role**을 검증하는 운영자 승인형 one-shot 경로를 먼저 별도 제안·테스트·승인한다. 일반 SSH 배포 계정에 DB 자격증명이나 임의 root 명령을 부여하지 않는다. 일반 Guard의 기본 거부 조건은 그대로 유지한다.
3. 배포 host lock을 획득, pending marker 없음 확인 후 기존 컨테이너/라우터/리비전/DB 식별자 보존. 운영자의 승인된 암호화 전체 DB·role/ACL·구성 백업을 생성하고 백업 checksum, 암호화·키 별도 보관, 빈 DB 복구 리허설에서 정책·전체 행/암호화 형식/복호화 검증을 완료한다. 실제 운영 백업의 성공 시각, 보존·복구 증거 없이 진행하지 않는다. backfill flag 비활성 및 독립 소유자 집계 legacy 0행도 확인한다.
4. 정확한 CI 승인 이미지의 기존 --migrate-db 진입점을 별도 migration 자격증명으로 같은 DB 네트워크에서 실행한다. Flyway V13/V14 성공 및 validate, app_user DELETE=true, profile column UPDATE만 허용, app_user RLS/정책 4개 및 dday RLS/정책 1개, 테이블 owner/role metadata를 검사한다. migration 트랜잭션 잠금과 앱 간 호환을 격리에서 검증하며 문제가 있으면 롤아웃 중지하고 pending 상태 기록과 별도 운영자 검토를 남긴다.
5. 새 후보 이미지를 비활성 슬롯에서 시작하고 health/ping, 보호 API 401, synthetic JWT를 이용한 격리 A/B 소유권 및 탈퇴 검증 결과를 확인한다. 운영 실계정 삭제/생성은 테스트하지 않는다. 정상일 때만 router 전환 및 기존 worker graceful drain, 리비전 marker 갱신과 DB 컨테이너 불변 확인. 전환 후 반대 슬롯도 같은 RLS 호환 버전으로 갱신 가능하도록 검증한다.
6. 실패 시 RLS 미지원 이미지로 복구하지 않는다. V13/V14 후 1단계 이미지는 D-Day/GUC 및 기존 인증/프로필 정책과 호환되지만 탈퇴에서 GUC를 바인딩하지 않아 DELETE 0행으로 실패하고 데이터가 삭제되지 않는다. 이전 앱은 Apple 설정이 활성인 경우 DB DELETE 실패 전에 제공자 revoke를 호출할 수 있으므로 탈퇴가 완전히 차단되었다고 단정하지 않는다. 현재 설정 유효성과 별개로 운영자에게 이 위험을 고지하고 phase2 탈퇴 context 지원 이미지로 forward recovery를 우선한다. 메서드별 임시 차단이 필요하면 별도 승인 후에만 적용한다. Flyway validate/future migration, 실제 구/신 앱 부팅 및 읽기/쓰기 호환은 격리 릴리스 리허설에서 검증하기 전 운영에 단정하지 않는다. RLS를 꺼서 복구하거나 RLS 없는 광범위 DELETE/BYPASSRLS를 주지 않는다. DB 자동 복원 금지.


## 참고

- [PostgreSQL 17 Row Security Policies](https://www.postgresql.org/docs/17/ddl-rowsecurity.html)
- [PostgreSQL 17 configuration settings / set_config](https://www.postgresql.org/docs/17/functions-admin.html#FUNCTIONS-ADMIN-SET)
- [PostgreSQL 17 CREATE VIEW](https://www.postgresql.org/docs/17/sql-createview.html)
- [PostgreSQL 17 pg_dump](https://www.postgresql.org/docs/17/app-pgdump.html)
- [PostgreSQL 17 pg_restore](https://www.postgresql.org/docs/17/app-pgrestore.html)
- [PostgreSQL 17 security releases](https://www.postgresql.org/support/security/17/)
- [Docker official PostgreSQL image initialization](https://github.com/docker-library/docs/blob/master/postgres/README.md)
