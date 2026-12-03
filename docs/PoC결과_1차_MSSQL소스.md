# PoC 1차 결과 (MSSQL 소스 기준)

| 항목 | 내용 |
|---|---|
| 수행일 | 2026-11-19 |
| 환경 | Windows 11, SQL Server 2022 Express(`.\SQLEXPRESS`), JDK 17.0.9 / 21.0.9, Maven 3.9.11, mssql-jdbc 12.8.1.jre11 |
| 코드 | `yonsei-sync\poc\` (`PocMain`, `DriverLoader`), 설정 `poc\config\poc.properties`(로컬 시험 계정 `ysync_test`) |
| 소스 | DB `YS_SRC_TEST` — `Y_MEMBER`/`Y_MCARDTYPE` (스크립트 `test\sql\01~04`) |
| 타깃 | DB `ZTBMS_YS_TEST` — `ZTBMS\bin\createTable.sql`(2011년판) 실행, 60개 테이블 |

## 결과

| # | 과제 | 결과 | 비고 |
|---|---|---|---|
| 1-1 | JDBC 접속 | ✅ (MSSQL 소스) | JDK 17·21 모두 동작. **Tibero JDBC는 미검증** |
| 1-2 | 뷰 조회 | ✅ | `VARCHAR(14)` 문자열 비교로 증분 조회, 한글 정상 |
| 1-3 | MSSQL Upsert | ✅ | `MERGE` 2회(insert→update), 배치·트랜잭션, 한글, 롤백 후 0건 확인 |
| 1-4 | SystemTray | ✅(부분) | 아이콘 등록·메뉴·툴팁·알림 호출 성공(16×16). **더블클릭·메뉴 클릭은 사람이 직접 확인 필요** |
| 1-5 | 격리 ClassLoader | ✅ | 앱 classpath에 드라이버 없이 `lib/` 폴더 jar를 `URLClassLoader`로 로드해 접속 |
| 1-6 | 무설치 실행 | ✅(부분) | `jlink` 최소 JRE **44MB**, PATH에 Java 없이 번들 JRE만으로 1-1~1-4 전부 통과 |
| 1-7 | Oracle | 보류 | |

## 확인된 사실 / 주의

1. **빈 문자열**: MSSQL은 `''`가 빈 문자열(null 아님). Oracle/Tibero는 NULL이므로 변환 로직은 둘 다 "값 없음"으로 처리해야 함(기술명세서 §13.5).
2. **타깃 스키마가 2011년판**: `ZTBMS\bin\createTable.sql`은 2011-01-31 파일이며 `GROUP_CODE`(기본 `'1234567890'`), `TB_COMPANY(CO_COMPANYCODE/CO_JIJUMCODE/CO_DEPARTCODE 3단)`를 가진다. 이 스크립트에는 **기존 연동 프로그램이 쓰는 `TB_EMPHIS`가 없고**(코드는 사용) PRD §5의 구조 가정과 다를 수 있다. → **현재 운영 중인 ZTBMS DB의 실제 스키마(최신 DDL 또는 테이블 정의 추출)를 확보해 PRD §5·변환 규칙을 재확정**해야 한다(3단계 착수 전).
3. 스키마 실행 중 오류 1건(`sp_addextendedproperty`, 확장 속성 설명)은 시험에 영향 없음.
4. `sqlcmd -i`에 `D:/...` 절대 경로를 주면 `D:`를 파일로 해석해 실패 → 해당 폴더로 이동 후 상대 경로 사용.
5. Windows 콘솔(cp949)에서 Java 한글 출력이 깨져 보이는 것은 표시 문제이며 데이터는 정상(UTF-8 변환 시 정상 확인).

## 미검증(다음 확인 대상)
- Tibero JDBC 접속(드라이버 클래스·URL·JDK 호환·jar 재배포 라이선스, J1~J3 / Q18) — 실접속 게이트
- 트레이 더블클릭/메뉴 동작의 육안 확인, 고DPI 아이콘
- `jpackage` 설치 프로그램(exe/msi, Inno Setup) 생성과 **깨끗한 Windows VM**에서의 설치·실행
- 5만 건 대량 조회·Upsert 성능(`04_seed_bulk.sql`)
