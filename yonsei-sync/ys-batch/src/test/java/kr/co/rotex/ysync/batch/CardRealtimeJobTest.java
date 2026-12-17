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

/** 로컬 MSSQL 통합 시험(Y_MCARDTYPE 실시간). 소스 변경이 필요한 시험은 끝에서 원복한다. */
class CardRealtimeJobTest {
    private Properties p;
    private SecretCipher cipher;
    private DbConnector connector;
    private AppConfig cfg;
    private CardRealtimeJob card;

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
            for (String t : new String[]{"TB_DEVICECARDNO", "TB_CARD", "TB_EMPLOYEE", "TB_POSI", "TB_COMPANY", "YS_PENDING",
                    "YS_MEMBER_HASH", "YS_CODEMAP", "YS_SYNC_ERROR", "YS_SYNC_CHANGE", "YS_SYNC_LOG", "YS_JOB_STATE"})
                st.executeUpdate("DELETE FROM " + t);
        }
        card = new CardRealtimeJob(() -> cfg, connector);
    }

    private void exec(boolean source, String... sqls) throws Exception {
        try (Connection c = source ? connector.openSource(cfg) : connector.openTarget(cfg); Statement st = c.createStatement()) {
            for (String s : sqls) st.executeUpdate(s);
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

    /** 읽기 기준 시각보다 항상 뒤이고 소스 DB 시각-5초보다는 앞서는 변경 시각(n이 클수록 늦음). */
    private static String ts(int n) {
        return java.time.LocalDateTime.now().minusSeconds(120).plusSeconds(3L * n)
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
    }

    private void daily() { new MemberDailyJob(() -> cfg, connector).run(); }

    @Test
    void appliesCards_memberPriority_pendingAndErrors_andIsIdempotent() throws Exception {
        daily();
        JobResult r1 = card.run();
        assertThat(r1.message()).doesNotContain("실패");

        // CA_GUBUN: RF=1, 모바일(NFC)=2, BLE=3 / CA_CARDTYPE: 1 정상, 2 분실, 3 정지
        assertThat(str("SELECT CA_GUBUN+CA_CARDTYPE FROM TB_CARD WHERE EM_CODE='S100000002'")).isEqualTo("11");
        assertThat(str("SELECT CA_GUBUN+CA_CARDTYPE FROM TB_CARD WHERE EM_CODE='S100000001'")).isEqualTo("21");
        // 분실=2, 정지=3, 졸업(퇴직) 구성원은 카드가 정상이어도 정지(3)
        assertThat(str("SELECT CA_CARDTYPE FROM TB_CARD WHERE EM_CODE='S200000005'")).isEqualTo("3");   // 분실도 3
        assertThat(str("SELECT CA_CARDTYPE FROM TB_CARD WHERE EM_CODE='S200000006'")).isEqualTo("3");
        // 우리 쪽에 없는 퇴직자(졸업)의 카드는 처리하지 않는다(카드도 보류도 만들지 않음).
        assertThat(count("SELECT COUNT(*) FROM TB_CARD WHERE EM_CODE='S200000002'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM YS_PENDING WHERE EM_CODE='S200000002'")).isZero();
        assertThat(str("SELECT CA_CARDTYPE FROM TB_CARD WHERE EM_CODE='S200000001'")).isEqualTo("1");   // 휴학=사용
        // 구성원 없는 카드는 보류(S4, S500000002는 상위부서가 없어도 지점 000으로 구성원이 반영되어 카드도 반영), 카드번호는 소스 M_CARDNO를 그대로 쓴다(모바일은 그대로, RF는 앞 8자리 + '*' 8자리)
        assertThat(count("SELECT COUNT(*) FROM YS_PENDING WHERE SOURCE='CARD' AND EM_CODE='S400000001'")).isEqualTo(1);
        assertThat(str("SELECT CO_JIJUMCODE FROM TB_EMPLOYEE WHERE EM_CODE='S500000002'")).isEqualTo("000");
        assertThat(count("SELECT COUNT(*) FROM TB_CARD WHERE EM_CODE='S500000002'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM TB_CARD WHERE EM_CODE IN ('S400000001')")).isZero();
        assertThat(count("SELECT COUNT(*) FROM TB_CARD WHERE EM_CODE='S500000001' AND CA_CARDNO='B05SHORT'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM TB_CARD WHERE EM_CODE='S100000002' AND CA_CARDNO='AB000002********'")).isEqualTo(1);   // RF: 앞 8자리 + '*'
        // 1인 1활성카드
        assertThat(count("SELECT COUNT(*) FROM (SELECT EM_CODE FROM TB_CARD WHERE CA_CARDTYPE='1' GROUP BY EM_CODE HAVING COUNT(*)>1) x")).isZero();

        // 같은 입력 재폴링: 변경·로그 없음
        long logs = count("SELECT COUNT(*) FROM YS_SYNC_LOG WHERE JOB_NAME='CARD_REALTIME'");
        long cards = count("SELECT COUNT(*) FROM TB_CARD");
        JobResult r2 = card.run();
        assertThat(r2.ok()).isZero();
        assertThat(r2.error()).isZero();
        assertThat(count("SELECT COUNT(*) FROM TB_CARD")).isEqualTo(cards);
        assertThat(count("SELECT COUNT(*) FROM YS_SYNC_LOG WHERE JOB_NAME='CARD_REALTIME'")).isEqualTo(logs);
        assertThat(count("SELECT COUNT(*) FROM YS_PENDING")).isEqualTo(1);
    }

    @Test
    void recentChanges_areHeldBack5Seconds_andFullRunReadsEverything() throws Exception {
        card.run();
        String now = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
        String orig;
        try (Connection c = connector.openSource(cfg); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT M_UPDT FROM Y_MCARDTYPE WHERE M_KEY='S100000003'")) { rs.next(); orig = rs.getString(1); }
        try {
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDSTOP='1',M_UPDT='" + now + "' WHERE M_KEY='S100000003'");
            card.run();   // 방금(5초 이내) 바뀐 행은 아직 읽지 않는다
            assertThat(str("SELECT CA_CARDTYPE FROM TB_CARD WHERE EM_CODE='S100000003'")).isEqualTo("1");
            Thread.sleep(6000);
            card.run();   // 5초가 지나면 읽는다
            assertThat(str("SELECT CA_CARDTYPE FROM TB_CARD WHERE EM_CODE='S100000003'")).isEqualTo("3");

            // 전체실행: 증분 기준을 무시하고 전체를 읽는다(이미 반영된 것은 무변경)
            JobResult f = card.runFull();
            assertThat(f.read()).isGreaterThanOrEqualTo(15);
            assertThat(f.message()).doesNotStartWith("실패");   // 소스의 불량 행(상위부서 없음 등)은 오류로 격리될 수 있다
        } finally {
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDSTOP='0',M_UPDT='" + orig + "' WHERE M_KEY='S100000003'");
        }
    }

    @Test
    void cardPolling_syncsMemberFromSource_withoutDailyBatch() throws Exception {
        card.run();   // 일배치 없이도 Y_MCARDTYPE.M_KEY = Y_MEMBER 키로 구성원을 가져온다
        assertThat(count("SELECT COUNT(*) FROM TB_EMPLOYEE WHERE EM_CODE='S100000002' AND CO_COMPANYCODE='001' AND CO_JIJUMCODE IS NOT NULL")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM TB_CARD WHERE EM_CODE='S100000002'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM YS_PENDING WHERE EM_CODE='S100000002'")).isZero();
        // 변경내역: 신규 사원·신규 카드가 필드와 함께 남는다
        assertThat(count("SELECT COUNT(*) FROM YS_SYNC_CHANGE WHERE SRC_KEY='S100000002' AND TARGET='EMPLOYEE' AND ACTION='INSERT'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM YS_SYNC_CHANGE WHERE SRC_KEY='S100000002' AND TARGET='CARD' AND ACTION='INSERT' AND DETAIL LIKE '%CA_CARDNO=%'")).isEqualTo(1);

        String origName, origUpdt;
        try (Connection c = connector.openSource(cfg); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT m.Y_NAME,t.M_UPDT FROM Y_MEMBER m JOIN Y_MCARDTYPE t ON t.M_KEY=m.Y_YEY WHERE m.Y_YEY='S100000002'")) {
            rs.next();
            origName = rs.getString(1);
            origUpdt = rs.getString(2);
        }
        try {
            exec(true, "UPDATE Y_MEMBER SET Y_NAME='변경이름' WHERE Y_YEY='S100000002'",
                    "UPDATE Y_MCARDTYPE SET M_UPDT='" + java.time.LocalDateTime.now().minusMinutes(1)
                            .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss")) + "' WHERE M_KEY='S100000002'");
            JobResult r = card.run();   // 카드가 다시 읽힐 때 변경된 구성원도 반영
            assertThat(r.ok()).as(r.message()).isEqualTo(1);   // 카드는 그대로이고 사원정보만 바뀌어도 성공
            assertThat(r.ok() + r.error() + r.skipped()).as(r.message()).isEqualTo(r.read());
            assertThat(str("SELECT EM_NAME FROM TB_EMPLOYEE WHERE EM_CODE='S100000002'")).isEqualTo("변경이름");
            assertThat(str("SELECT TOP 1 DETAIL FROM YS_SYNC_CHANGE WHERE SRC_KEY='S100000002' AND TARGET='EMPLOYEE' AND ACTION='UPDATE' ORDER BY CHG_ID DESC"))
                    .contains("EM_NAME(이름)").contains("→ 변경이름");
        } finally {
            exec(true, "UPDATE Y_MEMBER SET Y_NAME='" + origName.replace("'", "''") + "' WHERE Y_YEY='S100000002'",
                    "UPDATE Y_MCARDTYPE SET M_UPDT='" + origUpdt + "' WHERE M_KEY='S100000002'");
        }
    }

    @Test
    void pendingCard_isAppliedWhenMemberArrives() throws Exception {
        daily();
        card.run();
        assertThat(count("SELECT COUNT(*) FROM YS_PENDING WHERE EM_CODE='S400000001'")).isEqualTo(1);
        try {
            exec(true, "INSERT INTO Y_MEMBER VALUES (1,N'L1-A',N'공과대학',N'L2-1',N'테스트학과1','5',N'학부생',N'선행도착','','S400000001',1,'20260930000000','S4')");
            daily();
            JobResult r = card.run();
            assertThat(r.ok()).isGreaterThanOrEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM YS_PENDING WHERE EM_CODE='S400000001'")).isZero();
            assertThat(str("SELECT CA_CARDTYPE FROM TB_CARD WHERE EM_CODE='S400000001'")).isEqualTo("1");
        } finally {
            exec(true, "DELETE FROM Y_MEMBER WHERE Y_YEY='S400000001'");
        }
    }

    @Test
    void cardSwitch_copiesPermissions_revokesAndDeletesOld_andResendsOnStateChange() throws Exception {
        daily();
        card.run();
        assertThat(str("SELECT CA_CARDNO FROM TB_CARD WHERE EM_CODE='S300000001' AND CA_CARDTYPE='1'")).isEqualTo("AB000001********");
        exec(false, "INSERT INTO TB_DEVICECARDNO (GROUP_CODE,AC_NODENO,AC_ECUID,CA_CARDNO,DE_DOOR1,DE_DOOR2,DE_PERMIT,DE_RCVACK) "
                + "VALUES ('1234567890',1,'01','AB000001********','1','0','L','Y')");
        try {
            // 실물 → 모바일 전환(발급차수 증가)
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDTYPE='0',M_AUTHTYPE='0',M_CARDCNT='02',M_CARDNO='M05S300000001N02',M_UPDT='" + ts(1) + "' WHERE M_KEY='S300000001'");
            JobResult r = card.run();
            assertThat(r.ok()).as(r.message()).isEqualTo(1);
            assertThat(str("SELECT CA_CARDNO FROM TB_CARD WHERE EM_CODE='S300000001' AND CA_CARDTYPE='1'")).isEqualTo("M05S300000001N02");
            // 교체: 구카드는 TB_CARD에서 삭제, 구카드 권한은 N/N(컨트롤러에서 삭제되도록), 신카드로 권한 복사.
            assertThat(count("SELECT COUNT(*) FROM TB_CARD WHERE CA_CARDNO='AB000001********'")).isZero();
            assertThat(str("SELECT DE_PERMIT+DE_RCVACK FROM TB_DEVICECARDNO WHERE CA_CARDNO='AB000001********'")).isEqualTo("NN");
            assertThat(str("SELECT DE_PERMIT+DE_RCVACK+DE_DOOR1 FROM TB_DEVICECARDNO WHERE CA_CARDNO='M05S300000001N02'")).isEqualTo("LN1");
            assertThat(str("SELECT TOP 1 DETAIL FROM YS_SYNC_CHANGE WHERE SRC_KEY='S300000001' AND ACTION='REPLACE' ORDER BY CHG_ID DESC"))
                    .contains("AB000001********").contains("M05S300000001N02").contains("권한 복사 1건");

            // 분실(2): 권한은 지우지 않고 재전송 대기만, 해제(1)도 마찬가지
            exec(false, "UPDATE TB_DEVICECARDNO SET DE_RCVACK='Y' WHERE CA_CARDNO='M05S300000001N02'");
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDSTOP='1',M_UPDT='" + ts(2) + "' WHERE M_KEY='S300000001'");
            card.run();
            assertThat(str("SELECT CA_CARDTYPE FROM TB_CARD WHERE CA_CARDNO='M05S300000001N02'")).isEqualTo("3");   // 분실(M_CARDSTOP=1)도 3
            assertThat(str("SELECT TOP 1 DETAIL FROM YS_SYNC_CHANGE WHERE SRC_KEY='S300000001' AND TARGET='CARD' AND ACTION='UPDATE' ORDER BY CHG_ID DESC"))
                    .contains("CA_CARDTYPE(카드상태) 1 → 3").contains("DE_RCVACK=N");
            assertThat(str("SELECT DE_PERMIT+DE_RCVACK FROM TB_DEVICECARDNO WHERE CA_CARDNO='M05S300000001N02'")).isEqualTo("LN");
            exec(false, "UPDATE TB_DEVICECARDNO SET DE_RCVACK='Y' WHERE CA_CARDNO='M05S300000001N02'");
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDSTOP='0',M_UPDT='" + ts(3) + "' WHERE M_KEY='S300000001'");
            card.run();
            assertThat(str("SELECT CA_CARDTYPE FROM TB_CARD WHERE CA_CARDNO='M05S300000001N02'")).isEqualTo("1");
            assertThat(str("SELECT DE_PERMIT+DE_RCVACK FROM TB_DEVICECARDNO WHERE CA_CARDNO='M05S300000001N02'")).isEqualTo("LN");
        } finally {
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDTYPE='1',M_AUTHTYPE='2',M_CARDCNT='01',M_CARDNO='AB000001',M_CARDSTOP='0',M_UPDT='20260920100000' WHERE M_KEY='S300000001'");
        }
    }

    @Test
    void reissueAfterStoppedCard_copiesPermissionsFromStoppedCardAndDeletesIt() throws Exception {
        daily();
        card.run();
        exec(false, "INSERT INTO TB_DEVICECARDNO (GROUP_CODE,AC_NODENO,AC_ECUID,CA_CARDNO,DE_DOOR1,DE_DOOR2,DE_PERMIT,DE_RCVACK) "
                + "VALUES ('1234567890',1,'01','AB000001********','1','0','L','Y')");
        try {
            // 1) 기존 RF 카드 정지 -> TB_CARD=3, 권한은 L 유지
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDSTOP='2',M_UPDT='" + ts(1) + "' WHERE M_KEY='S300000001'");
            card.run();
            assertThat(str("SELECT CA_CARDTYPE FROM TB_CARD WHERE CA_CARDNO='AB000001********'")).isEqualTo("3");
            // 2) 재발급(새 모바일 카드, 정상) -> 정지 카드의 권한이 신규로 복사되고 정지 카드는 삭제
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDTYPE='0',M_AUTHTYPE='0',M_CARDCNT='02',M_CARDNO='M05S300000001N02',M_CARDSTOP='0',M_UPDT='" + ts(2) + "' WHERE M_KEY='S300000001'");
            JobResult r = card.run();
            assertThat(r.ok()).as(r.message()).isEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM TB_CARD WHERE CA_CARDNO='AB000001********'")).isZero();
            assertThat(str("SELECT CA_CARDTYPE FROM TB_CARD WHERE CA_CARDNO='M05S300000001N02'")).isEqualTo("1");
            assertThat(str("SELECT DE_PERMIT+DE_RCVACK+DE_DOOR1 FROM TB_DEVICECARDNO WHERE CA_CARDNO='M05S300000001N02'")).isEqualTo("LN1");
            assertThat(str("SELECT DE_PERMIT+DE_RCVACK FROM TB_DEVICECARDNO WHERE CA_CARDNO='AB000001********'")).isEqualTo("NN");
        } finally {
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDTYPE='1',M_AUTHTYPE='2',M_CARDCNT='01',M_CARDNO='AB000001',M_CARDSTOP='0',M_UPDT='20260920100000' WHERE M_KEY='S300000001'");
        }
    }

    @Test
    void newCardArrivingStopped_stillCopiesPermissionsAndDeletesOldCard() throws Exception {
        daily();
        card.run();
        exec(false, "INSERT INTO TB_DEVICECARDNO (GROUP_CODE,AC_NODENO,AC_ECUID,CA_CARDNO,DE_DOOR1,DE_DOOR2,DE_PERMIT,DE_RCVACK) "
                + "VALUES ('1234567890',1,'01','AB000001********','1','0','L','Y')");
        try {
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDTYPE='0',M_AUTHTYPE='1',M_CARDCNT='02',M_CARDNO='B05S300000001N02',M_CARDSTOP='1',M_UPDT='" + ts(2) + "' WHERE M_KEY='S300000001'");
            JobResult r = card.run();
            assertThat(r.ok()).as(r.message()).isEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM TB_CARD WHERE EM_CODE='S300000001'")).isEqualTo(1);
            assertThat(str("SELECT CA_CARDTYPE FROM TB_CARD WHERE CA_CARDNO='B05S300000001N02'")).isEqualTo("3");
            assertThat(str("SELECT DE_PERMIT+DE_RCVACK+DE_DOOR1 FROM TB_DEVICECARDNO WHERE CA_CARDNO='B05S300000001N02'")).isEqualTo("LN1");
            assertThat(str("SELECT DE_PERMIT+DE_RCVACK FROM TB_DEVICECARDNO WHERE CA_CARDNO='AB000001********'")).isEqualTo("NN");
        } finally {
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDTYPE='1',M_AUTHTYPE='2',M_CARDCNT='01',M_CARDNO='AB000001',M_CARDSTOP='0',M_UPDT='20260920100000' WHERE M_KEY='S300000001'");
        }
    }

    @Test
    void futureCursor_isResetInsteadOfBlockingRealtimeForever() throws Exception {
        daily();
        card.run();
        exec(false, "UPDATE YS_JOB_STATE SET LAST_KEY='20991231000000' WHERE JOB_NAME='CARD_REALTIME'");
        try {
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDSTOP='1',M_UPDT='" + java.time.LocalDateTime.now().minusMinutes(1)
                    .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss")) + "' WHERE M_KEY='S100000003'");
            JobResult r = card.run();
            assertThat(r.ok()).as(r.message()).isGreaterThan(0);
            assertThat(str("SELECT CA_CARDTYPE FROM TB_CARD WHERE EM_CODE='S100000003'")).isEqualTo("3");
            assertThat(str("SELECT LAST_KEY FROM YS_JOB_STATE WHERE JOB_NAME='CARD_REALTIME'")).isNotEqualTo("20991231000000");
        } finally {
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDSTOP='0',M_UPDT='20260901081500' WHERE M_KEY='S100000003'");
        }
    }

    private void permit(String cardNo, int node, String door1, String door2) throws Exception {
        exec(false, "INSERT INTO TB_DEVICECARDNO (GROUP_CODE,AC_NODENO,AC_ECUID,CA_CARDNO,DE_DOOR1,DE_DOOR2,DE_PERMIT,DE_RCVACK) "
                + "VALUES ('1234567890'," + node + ",'01','" + cardNo + "','" + door1 + "','" + door2 + "','L','Y')");
    }

    private String permission(String cardNo, int node) throws Exception {
        return str("SELECT DE_PERMIT+DE_RCVACK+DE_DOOR1+DE_DOOR2 FROM TB_DEVICECARDNO WHERE CA_CARDNO='" + cardNo + "' AND AC_NODENO=" + node);
    }

    @Test
    void cardTakenByLaterMember_revokesOldPermissionsAndFollowsNewOwnersPermissions() throws Exception {
        daily();
        card.run();
        String abc = "AB000002********", own = "AB000004********";
        permit(abc, 1, "1", "0");   // 이전 소유자만 가진 장치
        permit(abc, 3, "1", "0");   // 둘 다 가진 장치(문 설정이 다름)
        permit(own, 2, "1", "1");   // 새 소유자만 가진 장치
        permit(own, 3, "0", "1");
        try {
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDNO='AB000002',M_UPDT='" + ts(4) + "' WHERE M_KEY='S100000004'");
            JobResult r = card.run();
            assertThat(r.error()).as(r.message()).isZero();
            // 전체실행으로 이전 소유자의 행을 다시 읽어도 되돌아가지 않는다.
            for (int i = 0; i < 2; i++) {
                assertThat(str("SELECT EM_CODE FROM TB_CARD WHERE CA_CARDNO='" + abc + "'")).isEqualTo("S100000004");
                assertThat(count("SELECT COUNT(*) FROM TB_CARD WHERE CA_CARDNO='" + own + "'")).isZero();
                assertThat(permission(abc, 1)).isEqualTo("NN10");
                assertThat(permission(abc, 2)).isEqualTo("LN11");
                assertThat(permission(abc, 3)).isEqualTo("LN01");
                assertThat(permission(own, 2)).startsWith("NN");
                assertThat(permission(own, 3)).startsWith("NN");
                assertThat(card.runFull().error()).isZero();
            }
        } finally {
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDNO='AB000004',M_UPDT='20260901081500' WHERE M_KEY='S100000004'");
        }
    }

    @Test
    void cardTakenByMemberWithoutPreviousCard_leavesNoPermission() throws Exception {
        daily();
        card.run();
        String abc = "AB000002********";
        permit(abc, 1, "1", "0");
        exec(false, "DELETE FROM TB_CARD WHERE EM_CODE='S100000004'");
        try {
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDNO='AB000002',M_UPDT='" + ts(4) + "' WHERE M_KEY='S100000004'");
            card.run();
            assertThat(str("SELECT EM_CODE FROM TB_CARD WHERE CA_CARDNO='" + abc + "'")).isEqualTo("S100000004");
            assertThat(permission(abc, 1)).isEqualTo("NN10");
        } finally {
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDNO='AB000004',M_UPDT='20260901081500' WHERE M_KEY='S100000004'");
        }
    }

    @Test
    void switchingBackToPreviousCard_restoresPermissions() throws Exception {
        daily();
        card.run();
        String abc = "AB000002********";
        permit(abc, 1, "1", "0");
        try {
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDNO='AB999999',M_UPDT='" + ts(4) + "' WHERE M_KEY='S100000002'");
            card.run();
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDNO='AB000002',M_UPDT='" + ts(5) + "' WHERE M_KEY='S100000002'");
            card.run();
            assertThat(permission(abc, 1)).isEqualTo("LN10");
            assertThat(permission("AB999999********", 1)).startsWith("NN");
        } finally {
            exec(true, "UPDATE Y_MCARDTYPE SET M_CARDNO='AB000002',M_UPDT='20260901081500' WHERE M_KEY='S100000002'");
        }
    }

    @Test
    void dryRun_writesNothing() throws Exception {
        daily();
        cfg.dryRun = true;
        JobResult r = card.run();
        assertThat(r.ok()).isGreaterThan(30);
        assertThat(r.message()).contains("시험모드");
        assertThat(count("SELECT COUNT(*) FROM TB_CARD")).isZero();
        assertThat(count("SELECT COUNT(*) FROM YS_PENDING")).isZero();
        assertThat(count("SELECT COUNT(*) FROM YS_JOB_STATE WHERE JOB_NAME='CARD_REALTIME'")).isZero();
        // 시험 모드 커서는 메모리에만 있으므로 두 번째 폴링은 새 변경이 없다
        assertThat(card.run().ok()).isZero();
    }

    @Test
    void campusFilter_readsOnlyCardsOfConfiguredCampus() throws Exception {
        daily();
        long all, wonju;
        try (Connection c = connector.openSource(cfg); Statement st = c.createStatement()) {
            all = srcCount(st, "SELECT COUNT(*) FROM Y_MCARDTYPE");
            // 원주 구성원의 카드 + 주인이 Y_MEMBER에 없는 카드(캠퍼스를 모르므로 읽어서 보류 처리)
            wonju = srcCount(st, "SELECT COUNT(*) FROM Y_MCARDTYPE k WHERE EXISTS (SELECT 1 FROM Y_MEMBER m WHERE m.Y_YEY=k.M_KEY AND m.Y_CAMPUS=2)"
                    + " OR NOT EXISTS (SELECT 1 FROM Y_MEMBER m2 WHERE m2.Y_YEY=k.M_KEY)");
        }
        cfg.campus = "2";
        assertThat((long) card.run().read()).isEqualTo(wonju);
        assertThat(wonju).isLessThanOrEqualTo(all);
    }

    private static long srcCount(Statement st, String sql) throws Exception {
        try (ResultSet rs = st.executeQuery(sql)) { rs.next(); return rs.getLong(1); }
    }
}
