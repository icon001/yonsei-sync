package kr.co.rotex.ysync.batch;

import kr.co.rotex.ysync.core.JobResult;
import kr.co.rotex.ysync.core.SourceDbType;
import kr.co.rotex.ysync.infra.AppConfig;
import kr.co.rotex.ysync.infra.DbConnector;
import kr.co.rotex.ysync.infra.DriverLoader;
import kr.co.rotex.ysync.infra.SchemaInstaller;
import kr.co.rotex.ysync.infra.SecretCipher;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/** 로컬 MSSQL(YS_SRC_TEST → ZTBMS_YS_TEST) 통합 시험. test.local.properties 없으면 건너뜀. */
class MemberDailyJobTest {
    private Properties p;
    private SecretCipher cipher;
    private DbConnector connector;
    private AppConfig cfg;

    private static Properties local() {
        for (String f : new String[]{"test.local.properties", "../test.local.properties"}) {
            File file = new File(f);
            if (file.exists()) {
                try (FileInputStream in = new FileInputStream(file)) {
                    Properties pr = new Properties();
                    pr.load(new InputStreamReader(in, "UTF-8"));
                    return pr;
                } catch (Exception ignore) { }
            }
        }
        return null;
    }

    private AppConfig.Db db(String name) {
        AppConfig.Db d = new AppConfig.Db();
        d.url = "jdbc:sqlserver://" + p.getProperty("mssql.host") + ":" + p.getProperty("mssql.port")
                + ";databaseName=" + name + ";encrypt=false;trustServerCertificate=true";
        d.user = p.getProperty("mssql.user");
        d.passwordEnc = cipher.encrypt(p.getProperty("mssql.password"));
        return d;
    }

    @BeforeEach
    void setUp() throws Exception {
        p = local();
        Assumptions.assumeTrue(p != null, "test.local.properties 없음");
        String tgt = p.getProperty("mssql.tgtDb");
        Assumptions.assumeTrue(tgt.endsWith("_YS_TEST"), "시험용 타깃 DB가 아님");
        cipher = new SecretCipher("t");
        connector = new DbConnector(new DriverLoader(), cipher, () -> new File("no-such-dir"));
        cfg = new AppConfig();
        cfg.sourceType = SourceDbType.MSSQL;
        cfg.source = db(p.getProperty("mssql.srcDb"));
        cfg.target = db(tgt);
        cfg.dryRun = false;
        cfg.campus = "";   // 기존 시험 데이터는 캠퍼스가 섞여 있으므로 전체 대상으로 시험
        try (Connection c = connector.openTarget(cfg); Statement st = c.createStatement()) {
            SchemaInstaller.install(c);
            st.executeUpdate("IF COL_LENGTH('TB_EMPLOYEE','WG_CODE') IS NULL ALTER TABLE TB_EMPLOYEE ADD WG_CODE varchar(1) NULL");   // 운영 ZTBMS에는 이미 있음
            st.executeUpdate("IF OBJECT_ID('TB_WORKGUBUN') IS NULL CREATE TABLE TB_WORKGUBUN (GROUP_CODE varchar(10) NOT NULL, "
                    + "WG_CODE int NOT NULL, WG_TYPE varchar(1) NULL, WG_NAME varchar(100) NULL)");   // 운영 ZTBMS에는 이미 있음
            st.executeUpdate("DELETE FROM TB_WORKGUBUN");
            st.executeUpdate("INSERT INTO TB_WORKGUBUN VALUES ('"+ cfg.groupCode +"',3,'3','퇴직')");   // 옛 값: 이름·구분을 고쳐야 한다
            for (String t : new String[]{"TB_EMPLOYEE", "TB_CARD", "TB_POSI", "TB_COMPANY", "YS_MEMBER_HASH",
                    "YS_CODEMAP", "YS_SYNC_ERROR", "YS_SYNC_CHANGE", "YS_SYNC_LOG", "YS_JOB_STATE"})
                st.executeUpdate("DELETE FROM " + t);
        }
    }

    private long count(String sql) throws Exception {
        try (Connection c = connector.openTarget(cfg); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private String str(String sql) throws Exception {
        try (Connection c = connector.openTarget(cfg); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private JobResult run() { return new MemberDailyJob(() -> cfg, connector).run(); }

    @Test
    void dryRun_writesNothingButLogs() throws Exception {
        cfg.dryRun = true;
        JobResult r = run();
        assertThat(r.read()).isGreaterThan(40);
        assertThat(r.ok()).isGreaterThan(40);
        assertThat(r.message()).contains("시험모드");
        assertThat(count("SELECT COUNT(*) FROM TB_EMPLOYEE")).isZero();
        assertThat(count("SELECT COUNT(*) FROM TB_COMPANY")).isZero();
        assertThat(count("SELECT COUNT(*) FROM YS_CODEMAP")).isZero();
        assertThat(count("SELECT COUNT(*) FROM YS_MEMBER_HASH")).isZero();
        assertThat(count("SELECT COUNT(*) FROM YS_JOB_STATE")).isZero();
        assertThat(count("SELECT COUNT(*) FROM YS_SYNC_LOG WHERE DRY_RUN=1")).isEqualTo(1);
    }

    @Test
    void realRun_appliesRules_isolatesErrors_andIsIdempotent() throws Exception {
        JobResult r1 = run();
        assertThat(r1.error()).as(r1.message()).isEqualTo(2);   // 중복 키 2 (상위부서 없음은 지점 000으로 반영)
        assertThat(r1.ok() + r1.error() + r1.skipped()).as(r1.message()).isEqualTo(r1.read());
        assertThat(count("SELECT COUNT(*) FROM TB_EMPLOYEE")).isEqualTo(r1.ok());
        assertThat(count("SELECT COUNT(*) FROM YS_SYNC_ERROR WHERE ERR_CODE='ORG_MISSING'")).isZero();
        // 변경내역: 신규 반영한 사원마다 1건, 근무구분 포함
        assertThat(count("SELECT COUNT(*) FROM YS_SYNC_CHANGE WHERE TARGET='EMPLOYEE' AND ACTION='INSERT'")).isEqualTo(r1.ok());
        assertThat(str("SELECT DETAIL FROM YS_SYNC_CHANGE WHERE SRC_KEY='S200000001'")).contains("WG_CODE=2");
        assertThat(str("SELECT CO_JIJUMCODE FROM TB_EMPLOYEE WHERE EM_CODE='S500000002'")).isEqualTo("000");
        assertThat(count("SELECT COUNT(*) FROM YS_SYNC_ERROR WHERE ERR_CODE='DUP_KEY'")).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM TB_EMPLOYEE WHERE EM_CODE='S500000003'")).isZero();

        // 이름 20바이트 초과 → 절단 + 경고(오류 아님)
        assertThat(count("SELECT COUNT(*) FROM TB_EMPLOYEE WHERE EM_CODE='S500000001' AND DATALENGTH(EM_NAME)<=20")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM YS_SYNC_ERROR WHERE ERR_CODE='W_NAME_TRUNC'")).isGreaterThanOrEqualTo(1);

        // 상태: 휴학(2)은 사용, 졸업/제적/수료는 퇴직일 세팅
        assertThat(str("SELECT EM_RETIREDATE FROM TB_EMPLOYEE WHERE EM_CODE='S200000001'")).isNull();
        // 퇴직자(졸업·제적·수료)가 우리 쪽에 없으면 처리하지 않는다.
        assertThat(count("SELECT COUNT(*) FROM TB_EMPLOYEE WHERE EM_CODE IN ('S200000002','S200000003','S200000004')")).isZero();
        // 근무구분(TB_WORKGUBUN): Y_STATUS와 같은 코드 + 학부생수료(5)/그 외 수료(6), WG_TYPE 1·1·3·3·1·2
        assertThat(count("SELECT COUNT(*) FROM TB_WORKGUBUN")).isEqualTo(6);
        assertThat(str("SELECT WG_NAME FROM TB_WORKGUBUN WHERE WG_CODE=3")).isEqualTo("졸업");
        assertThat(count("SELECT COUNT(*) FROM TB_WORKGUBUN WHERE WG_TYPE='1' AND WG_CODE IN (1,2,5)")).isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM TB_WORKGUBUN WHERE WG_TYPE='3' AND WG_CODE IN (3,4)")).isEqualTo(2);
        assertThat(str("SELECT WG_TYPE FROM TB_WORKGUBUN WHERE WG_CODE=6")).isEqualTo("2");
        // WG_CODE: 재학 1, 휴학 2
        assertThat(str("SELECT WG_CODE FROM TB_EMPLOYEE WHERE EM_CODE='S200000001'")).isEqualTo("2");
        assertThat(count("SELECT COUNT(*) FROM TB_EMPLOYEE WHERE WG_CODE IS NULL")).isZero();

        // 회사코드 '001' 고정, 지점코드=Y_LEVEL1 매핑, 부서코드=Y_LEVEL2 매핑(없으면 000)
        assertThat(count("SELECT COUNT(*) FROM TB_EMPLOYEE WHERE CO_COMPANYCODE<>'001' OR CO_JIJUMCODE IS NULL OR CO_DEPARTCODE IS NULL")).isZero();
        assertThat(count("SELECT COUNT(*) FROM TB_COMPANY WHERE CO_COMPANYCODE<>'001'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM TB_COMPANY WHERE CO_JIJUMCODE='000' AND CO_DEPARTCODE='000'")).isEqualTo(1);   // 회사 행
        assertThat(count("SELECT COUNT(*) FROM TB_EMPLOYEE e WHERE NOT EXISTS (SELECT 1 FROM TB_COMPANY c WHERE c.CO_COMPANYCODE=e.CO_COMPANYCODE "
                + "AND c.CO_JIJUMCODE=e.CO_JIJUMCODE AND c.CO_DEPARTCODE=e.CO_DEPARTCODE)")).isZero();

        // 조직·직위 자동 등록
        assertThat(count("SELECT COUNT(*) FROM TB_COMPANY WHERE CO_GUBUN='2'")).isGreaterThan(0);
        // 구분 규칙: 1=회사(000/000), 2=지점(부서 000), 3=부서
        assertThat(count("SELECT COUNT(*) FROM TB_COMPANY WHERE CO_GUBUN='1' AND NOT (CO_JIJUMCODE='000' AND CO_DEPARTCODE='000')")).isZero();
        assertThat(count("SELECT COUNT(*) FROM TB_COMPANY WHERE CO_GUBUN='2' AND (CO_JIJUMCODE='000' OR CO_DEPARTCODE<>'000')")).isZero();
        assertThat(count("SELECT COUNT(*) FROM TB_COMPANY WHERE CO_GUBUN='3' AND CO_DEPARTCODE='000'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM TB_COMPANY WHERE CO_DEPARTCODE<>'000' AND CO_GUBUN<>'3'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM TB_POSI")).isGreaterThan(0);
        long companies = count("SELECT COUNT(*) FROM TB_COMPANY");
        long codemap = count("SELECT COUNT(*) FROM YS_CODEMAP");

        // 같은 입력 재실행: 오류 행만 다시 읽히고 정상 행은 전부 변경 없음, 코드 매핑 고정
        JobResult r2 = run();
        assertThat(r2.ok()).isZero();
        assertThat(r2.error()).isEqualTo(2);
        assertThat(r2.ok() + r2.error() + r2.skipped()).as(r2.message()).isEqualTo(r2.read());
        assertThat(count("SELECT COUNT(*) FROM TB_EMPLOYEE")).isEqualTo(r1.ok());
        assertThat(count("SELECT COUNT(*) FROM TB_COMPANY")).isEqualTo(companies);
        assertThat(count("SELECT COUNT(*) FROM YS_CODEMAP")).isEqualTo(codemap);
        assertThat(count("SELECT COUNT(*) FROM YS_SYNC_LOG")).isEqualTo(2);
        // 전체실행: 증분 기준과 무관하게 처음부터 읽지만, 이미 반영된 구성원은 무변경이다. 저장된 기준 시각은 뒤로 가지 않는다.
        String cursor = str("SELECT LAST_KEY FROM YS_JOB_STATE WHERE JOB_NAME='MEMBER_DAILY'");
        JobResult rf = new MemberDailyJob(() -> cfg, connector).runFull();
        assertThat(rf.read()).isGreaterThan(r1.ok());
        assertThat(rf.ok()).isZero();
        assertThat(str("SELECT LAST_KEY FROM YS_JOB_STATE WHERE JOB_NAME='MEMBER_DAILY'")).isGreaterThanOrEqualTo(cursor);
        assertThat(count("SELECT COUNT(*) FROM YS_SYNC_LOG")).isEqualTo(3);
        // 한 번 맞춘 뒤에는 다시 맞추지 않는다: 값을 바꿔도 다음 일배치가 되돌리지 않고, 기록(WORKGUBUN_SETUP)이 남아 있다.
        assertThat(count("SELECT COUNT(*) FROM YS_JOB_STATE WHERE JOB_NAME='WORKGUBUN_SETUP'")).isEqualTo(1);
        try (Connection c = connector.openTarget(cfg); Statement st = c.createStatement()) {
            st.executeUpdate("UPDATE TB_WORKGUBUN SET WG_NAME=N'수동수정' WHERE WG_CODE=1");
        }
        run();
        assertThat(str("SELECT WG_NAME FROM TB_WORKGUBUN WHERE WG_CODE=1")).isEqualTo("수동수정");
    }

    @Test
    void legacyExpireTrigger_doesNotBreakInsertOrUpdate() throws Exception {
        // 기존 ZTBMS의 TB_EMPLOYEE UPDATE 트리거 재현: 0건 UPDATE에도 발동하면 CO_COMPANYCODE=NULL로 실패한다.
        try (Connection c = connector.openTarget(cfg); Statement st = c.createStatement()) {
            st.executeUpdate("IF OBJECT_ID('TB_EMPLOYEEEXPIRECHANGE') IS NULL CREATE TABLE TB_EMPLOYEEEXPIRECHANGE "
                    + "(CO_COMPANYCODE varchar(3) NOT NULL, EM_CODE varchar(50), EM_OLDEXPIRE varchar(8), EM_NEWEXPIRE varchar(8))");
            st.executeUpdate("IF COL_LENGTH('TB_EMPLOYEE','EM_EXPIRUSE') IS NULL ALTER TABLE TB_EMPLOYEE ADD EM_EXPIRUSE varchar(1) NULL");
            st.executeUpdate("IF OBJECT_ID('trg_TB_EMPLOYEEEXPIRECHANGE_Update') IS NOT NULL DROP TRIGGER trg_TB_EMPLOYEEEXPIRECHANGE_Update");
            st.executeUpdate("CREATE TRIGGER trg_TB_EMPLOYEEEXPIRECHANGE_Update ON TB_EMPLOYEE FOR UPDATE AS BEGIN "
                    + "declare @co varchar(50) declare @em varchar(50) declare @o varchar(8) declare @n varchar(8) declare @g varchar(10) "
                    + "if UPDATE(EM_RETIREDATE) begin select @g=GROUP_CODE,@co=co_companycode,@em=em_code,@o=em_retiredate from deleted "
                    + "select @n=em_retiredate from inserted insert into TB_EMPLOYEEEXPIRECHANGE(CO_COMPANYCODE,EM_CODE,EM_OLDEXPIRE,EM_NEWEXPIRE) values (@co,@em,@o,@n) "
                    + "update TB_EMPLOYEE set EM_EXPIRUSE='N' where GROUP_CODE=@g and CO_COMPANYCODE=@co and em_code=@em end END");
            st.executeUpdate("DELETE FROM TB_EMPLOYEEEXPIRECHANGE");
        }
        try {
            JobResult r1 = run();
            assertThat(r1.error()).as(r1.message()).isEqualTo(2);   // 중복 키 2 (트리거 오류 없음)
            assertThat(count("SELECT COUNT(*) FROM TB_EMPLOYEE")).isEqualTo(r1.ok());
            assertThat(count("SELECT COUNT(*) FROM YS_SYNC_ERROR WHERE ERR_CODE='DB_ERROR'")).isZero();
        } finally {
            try (Connection c = connector.openTarget(cfg); Statement st = c.createStatement()) {
                st.executeUpdate("DROP TRIGGER trg_TB_EMPLOYEEEXPIRECHANGE_Update");
                st.executeUpdate("DROP TABLE TB_EMPLOYEEEXPIRECHANGE");
            }
        }
    }

    /** 이미 우리 쪽에 있는(재직 상태의) 사원을 만들어 둔다. */
    private void seedEmployee(String code) throws Exception {
        try (Connection c = connector.openTarget(cfg); Statement st = c.createStatement()) {
            st.executeUpdate("INSERT INTO TB_COMPANY (GROUP_CODE,CO_COMPANYCODE,CO_JIJUMCODE,CO_DEPARTCODE,CO_NAME,CO_GUBUN) "
                    + "SELECT '1234567890','001','000','000','연세대학교','1' WHERE NOT EXISTS (SELECT 1 FROM TB_COMPANY WHERE CO_COMPANYCODE='001' AND CO_JIJUMCODE='000' AND CO_DEPARTCODE='000')");
            st.executeUpdate("INSERT INTO TB_EMPLOYEE (GROUP_CODE,EM_CODE,CO_COMPANYCODE,CO_JIJUMCODE,CO_DEPARTCODE,PO_POSICODE,EM_NAME,WG_CODE,EM_UPDATEOPERATOR) "
                    + "VALUES ('1234567890','" + code + "','001','000','000','005','기존사원','1','YSYNC')");
        }
    }

    @Test
    void retiredMember_updatesExistingEmployee_butLeavesCardsAlone() throws Exception {
        seedEmployee("S200000002");
        run();
        try (Connection c = connector.openTarget(cfg); Statement st = c.createStatement()) {
            st.executeUpdate("INSERT INTO TB_CARD (GROUP_CODE,CA_CARDNO,CA_GUBUN,CA_CARDTYPE,CO_COMPANYCODE,EM_CODE) "
                    + "SELECT GROUP_CODE,'TESTCARD01','1','1',CO_COMPANYCODE,EM_CODE FROM TB_EMPLOYEE WHERE EM_CODE='S200000002'");
            // 이미 반영된 해시를 지워 재처리를 유도(원본 변경 없이 퇴직 처리 경로를 다시 태움)
            st.executeUpdate("INSERT INTO TB_DEVICECARDNO (GROUP_CODE,AC_NODENO,AC_ECUID,CA_CARDNO,DE_DOOR1,DE_DOOR2,DE_PERMIT,DE_RCVACK) "
                    + "VALUES ('1234567890',1,'01','TESTCARD01','1','0','L','Y')");
            st.executeUpdate("DELETE FROM YS_MEMBER_HASH WHERE EM_CODE='S200000002'");
            st.executeUpdate("DELETE FROM YS_JOB_STATE");   // 증분 기준도 초기화해 다시 읽히게 함
        }
        run();
        assertThat(str("SELECT WG_CODE FROM TB_EMPLOYEE WHERE EM_CODE='S200000002'")).isEqualTo("3");
        // 퇴직일은 원본 Y_UPDT가 아니라 퇴직으로 연동한 오늘이다.
        assertThat(str("SELECT EM_RETIREDATE FROM TB_EMPLOYEE WHERE EM_CODE='S200000002'"))
                .isEqualTo(java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE));
        // 퇴직이어도 카드 상태·권한은 건드리지 않는다(카드 상태는 M_CARDSTOP으로만 결정).
        assertThat(str("SELECT CA_CARDTYPE FROM TB_CARD WHERE CA_CARDNO='TESTCARD01'")).isEqualTo("1");
        assertThat(str("SELECT DE_PERMIT+DE_RCVACK FROM TB_DEVICECARDNO WHERE CA_CARDNO='TESTCARD01'")).isEqualTo("LY");
    }

    @Test
    void statusChange_marksEmployeeCardsForResend() throws Exception {
        seedEmployee("S200000002");   // 재직(1) → 원본은 졸업(3)
        try (Connection c = connector.openTarget(cfg); Statement st = c.createStatement()) {
            st.executeUpdate("DELETE FROM TB_DEVICECARDNO WHERE CA_CARDNO IN ('TESTCARD03','TESTCARD04')");
            st.executeUpdate("INSERT INTO TB_CARD (GROUP_CODE,CA_CARDNO,CA_GUBUN,CA_CARDTYPE,CO_COMPANYCODE,EM_CODE) "
                    + "VALUES ('1234567890','TESTCARD03','1','1','001','S200000002')");
            for (String card : new String[]{"TESTCARD03", "TESTCARD04"})   // 04는 이 사원의 카드가 아니다
                st.executeUpdate("INSERT INTO TB_DEVICECARDNO (GROUP_CODE,AC_NODENO,AC_ECUID,CA_CARDNO,DE_DOOR1,DE_DOOR2,DE_PERMIT,DE_RCVACK) "
                        + "VALUES ('1234567890',1,'01','" + card + "','1','0','L','Y')");
        }
        run();
        assertThat(str("SELECT DE_PERMIT+DE_RCVACK FROM TB_DEVICECARDNO WHERE CA_CARDNO='TESTCARD03'")).isEqualTo("LN");
        assertThat(str("SELECT DE_PERMIT+DE_RCVACK FROM TB_DEVICECARDNO WHERE CA_CARDNO='TESTCARD04'")).isEqualTo("LY");
        assertThat(str("SELECT CA_CARDTYPE FROM TB_CARD WHERE CA_CARDNO='TESTCARD03'")).isEqualTo("1");
        assertThat(str("SELECT DETAIL FROM YS_SYNC_CHANGE WHERE SRC_KEY='S200000002'")).contains("DE_RCVACK=N) 1건");
    }

    @Test
    void retiredOverKeepPeriod_deletesEmployeeAndCard_butRevokesPermissionsToNN() throws Exception {
        seedEmployee("S200000002");
        run();
        try (Connection c = connector.openTarget(cfg); Statement st = c.createStatement()) {
            st.executeUpdate("INSERT INTO TB_CARD (GROUP_CODE,CA_CARDNO,CA_GUBUN,CA_CARDTYPE,CO_COMPANYCODE,EM_CODE) "
                    + "SELECT GROUP_CODE,'TESTCARD02','1','1',CO_COMPANYCODE,EM_CODE FROM TB_EMPLOYEE WHERE EM_CODE='S200000002'");
            st.executeUpdate("INSERT INTO TB_DEVICECARDNO (GROUP_CODE,AC_NODENO,AC_ECUID,CA_CARDNO,DE_DOOR1,DE_DOOR2,DE_PERMIT,DE_RCVACK) "
                    + "VALUES ('1234567890',1,'01','TESTCARD02','1','0','L','Y')");
            // 퇴직일을 2년 전으로(보관 12개월 초과)
            st.executeUpdate("UPDATE TB_EMPLOYEE SET EM_RETIREDATE='20240101' WHERE EM_CODE='S200000002'");
        }
        run();
        assertThat(count("SELECT COUNT(*) FROM TB_EMPLOYEE WHERE EM_CODE='S200000002'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM TB_CARD WHERE CA_CARDNO='TESTCARD02'")).isZero();
        // 카드권한은 지우지 않고 N/N으로 바꿔 컨트롤러에서 삭제되게 한다.
        assertThat(str("SELECT DE_PERMIT+DE_RCVACK FROM TB_DEVICECARDNO WHERE CA_CARDNO='TESTCARD02'")).isEqualTo("NN");
        assertThat(count("SELECT COUNT(*) FROM YS_MEMBER_HASH WHERE EM_CODE='S200000002'")).isZero();
        // 보관 기간 안의 퇴직자와 재직자는 그대로
        assertThat(count("SELECT COUNT(*) FROM TB_EMPLOYEE WHERE EM_CODE='S100000001'")).isEqualTo(1);
    }

    @Test
    void retiredDate_isSyncDateNotSourceUpdt_andKeptOnLaterUpdates() throws Exception {
        cfg.retiredKeepMonths = 1;   // 원본 Y_UPDT(2026-09)로 판단하면 이미 만료지만, 퇴직일은 연동한 오늘이므로 삭제되지 않는다
        seedEmployee("S200000002");
        run();
        String today = java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
        assertThat(str("SELECT EM_RETIREDATE FROM TB_EMPLOYEE WHERE EM_CODE='S200000002'")).isEqualTo(today);
        // 이후 다시 연동돼도 퇴직일은 처음 연동한 날 그대로
        try (Connection c = connector.openTarget(cfg); Statement st = c.createStatement()) {
            st.executeUpdate("UPDATE TB_EMPLOYEE SET EM_RETIREDATE='20260101' WHERE EM_CODE='S200000002'");
            st.executeUpdate("DELETE FROM YS_MEMBER_HASH WHERE EM_CODE='S200000002'");
        }
        cfg.retiredKeepMonths = 0;   // 삭제 없이 갱신만 확인
        run();
        assertThat(str("SELECT EM_RETIREDATE FROM TB_EMPLOYEE WHERE EM_CODE='S200000002'")).isEqualTo("20260101");
        // 우리 쪽에 없던 퇴직자는 만들지 않는다.
        assertThat(count("SELECT COUNT(*) FROM TB_EMPLOYEE WHERE EM_CODE IN ('S200000003','S200000004')")).isZero();
        assertThat(count("SELECT COUNT(*) FROM TB_EMPLOYEE WHERE EM_CODE='S200000001'")).isEqualTo(1);   // 휴직은 대상 아님
    }

    @Test
    void backToActive_setsRetireDateTo99991231() throws Exception {
        run();
        try (Connection c = connector.openTarget(cfg); Statement st = c.createStatement()) {
            st.executeUpdate("UPDATE TB_EMPLOYEE SET EM_RETIREDATE='20260101' WHERE EM_CODE='S200000001'");   // 재직(휴학) 상태인 사원에 옛 퇴직일이 남아 있는 경우
            st.executeUpdate("DELETE FROM YS_MEMBER_HASH WHERE EM_CODE='S200000001'");
            st.executeUpdate("DELETE FROM YS_JOB_STATE");   // 증분 기준 초기화로 다시 읽히게 함
        }
        run();
        assertThat(str("SELECT EM_RETIREDATE FROM TB_EMPLOYEE WHERE EM_CODE='S200000001'")).isEqualTo("99991231");
        assertThat(str("SELECT TOP 1 DETAIL FROM YS_SYNC_CHANGE WHERE SRC_KEY='S200000001' AND ACTION='UPDATE' ORDER BY CHG_ID DESC"))
                .contains("EM_RETIREDATE(퇴직일) 20260101 → 99991231");
    }

    @Test
    void campusFilter_readsOnlyConfiguredCampus() throws Exception {
        long all, seoul, wonju;
        try (Connection c = connector.openSource(cfg); Statement st = c.createStatement()) {
            all = cnt(st, "SELECT COUNT(*) FROM Y_MEMBER");
            seoul = cnt(st, "SELECT COUNT(*) FROM Y_MEMBER WHERE Y_CAMPUS=1");
            wonju = cnt(st, "SELECT COUNT(*) FROM Y_MEMBER WHERE Y_CAMPUS=2");
        }
        cfg.dryRun = true;
        cfg.campus = "";
        assertThat((long) run().read()).isEqualTo(all);
        cfg.campus = "1";
        assertThat((long) run().read()).isEqualTo(seoul);
        cfg.campus = "2";
        assertThat((long) run().read()).isEqualTo(wonju);
    }

    private static long cnt(Statement st, String sql) throws Exception {
        try (ResultSet rs = st.executeQuery(sql)) { rs.next(); return rs.getLong(1); }
    }
}
