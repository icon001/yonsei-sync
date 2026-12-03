package kr.co.rotex.ysync.infra;

import kr.co.rotex.ysync.core.SourceDbType;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileInputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class AdminRepoTest {
    private static Properties local() {
        for (String p : new String[]{"test.local.properties", "../test.local.properties"}) {
            File f = new File(p);
            if (f.exists()) {
                try (FileInputStream in = new FileInputStream(f)) {
                    Properties pr = new Properties();
                    pr.load(new java.io.InputStreamReader(in, "UTF-8"));
                    return pr;
                } catch (Exception ignore) { }
            }
        }
        return null;
    }

    @Test
    void logsErrorsPending_queryAndDelete() throws Exception {
        Properties p = local();
        Assumptions.assumeTrue(p != null, "test.local.properties 없음");
        String url = "jdbc:sqlserver://" + p.getProperty("mssql.host") + ":" + p.getProperty("mssql.port")
                + ";databaseName=" + p.getProperty("mssql.tgtDb") + ";encrypt=false;trustServerCertificate=true";
        try (Connection con = new DriverLoader().connect(new File("no-such-dir"), SourceDbType.MSSQL.defaultDriverClass(),
                url, p.getProperty("mssql.user"), p.getProperty("mssql.password"))) {
            SchemaInstaller.install(con);
            String job = "ZZ_ADMIN_TEST";
            String key = "ZZADM001";
            long logId;
            try (Statement st = con.createStatement()) {
                st.executeUpdate("DELETE FROM YS_SYNC_ERROR WHERE SRC_KEY='" + key + "'");
                st.executeUpdate("DELETE FROM YS_PENDING WHERE EM_CODE='" + key + "'");
                st.executeUpdate("DELETE FROM YS_SYNC_CHANGE WHERE SRC_KEY='" + key + "'");
                st.executeUpdate("DELETE FROM YS_SYNC_LOG WHERE JOB_NAME='" + job + "'");
                st.executeUpdate("INSERT INTO YS_SYNC_LOG (JOB_NAME,STARTED_AT,FINISHED_AT,READ_CNT,OK_CNT,ERR_CNT,DRY_RUN,MESSAGE) "
                        + "VALUES ('" + job + "',GETDATE(),GETDATE(),3,2,1,1,N'시험')");
                try (ResultSet rs = st.executeQuery("SELECT MAX(LOG_ID) FROM YS_SYNC_LOG WHERE JOB_NAME='" + job + "'")) { rs.next(); logId = rs.getLong(1); }
                st.executeUpdate("INSERT INTO YS_SYNC_ERROR (LOG_ID,SRC_KEY,ERR_CODE,MESSAGE) VALUES (" + logId + ",'" + key + "','E1',N'오류')");
                st.executeUpdate("INSERT INTO YS_PENDING (EM_CODE,SOURCE,REASON,PAYLOAD) VALUES ('" + key + "','CARD','NO_MEMBER',N'{}')");
                st.executeUpdate("INSERT INTO YS_SYNC_CHANGE (LOG_ID,SRC_KEY,TARGET,ACTION,DETAIL) VALUES (" + logId + ",'" + key + "','CARD','UPDATE',N'CA_CARDTYPE 1 → 3')");
            }
            try {
                List<Object[]> logs = AdminRepo.logs(con, job, 10);
                assertThat(logs).hasSize(1);
                assertThat(logs.get(0)[2]).isEqualTo(job);
                assertThat(logs.get(0)[7]).isEqualTo("예");          // 시험 모드 표시
                assertThat(logs.get(0)[1]).isInstanceOf(String.class); // 시각은 문자열로 변환

                List<Object[]> errs = AdminRepo.errors(con, 5000);
                Object[] e = errs.stream().filter(r -> key.equals(r[3])).findFirst().orElseThrow();
                assertThat(e[2]).isEqualTo(job);                       // 작업명은 LOG 조인
                assertThat(AdminRepo.pending(con, 5000)).anyMatch(r -> key.equals(r[2]));

                assertThat(AdminRepo.deleteErrors(con, List.of(((Number) e[0]).longValue()))).isEqualTo(1);
                assertThat(AdminRepo.errors(con, 5000)).noneMatch(r -> key.equals(r[3]));

                Object[] pe = AdminRepo.pending(con, 5000).stream().filter(r -> key.equals(r[2])).findFirst().orElseThrow();
                assertThat(AdminRepo.deletePending(con, List.of(((Number) pe[0]).longValue()))).isEqualTo(1);
                assertThat(AdminRepo.deletePending(con, List.of())).isZero();
                List<Object[]> chg = AdminRepo.changes(con, job, key, 10);
                assertThat(chg).hasSize(1);
                assertThat(chg.get(0)[6]).isEqualTo("CA_CARDTYPE 1 → 3");
                assertThat(AdminRepo.changes(con, "NO_SUCH_JOB", null, 10)).isEmpty();
                assertThat(AdminRepo.logs(con, "NO_SUCH_JOB", 10)).isEmpty();
            } finally {
                try (Statement st = con.createStatement()) {
                    st.executeUpdate("DELETE FROM YS_SYNC_ERROR WHERE SRC_KEY='" + key + "'");
                    st.executeUpdate("DELETE FROM YS_PENDING WHERE EM_CODE='" + key + "'");
                    st.executeUpdate("DELETE FROM YS_SYNC_CHANGE WHERE SRC_KEY='" + key + "'");
                    st.executeUpdate("DELETE FROM YS_SYNC_LOG WHERE JOB_NAME='" + job + "'");
                }
            }
        }
    }
}
