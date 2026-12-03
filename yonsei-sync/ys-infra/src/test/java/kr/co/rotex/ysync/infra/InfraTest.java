package kr.co.rotex.ysync.infra;

import kr.co.rotex.ysync.core.SourceDbType;
import kr.co.rotex.ysync.core.Values;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileInputStream;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InfraTest {

    @Test
    void cipher_roundTrip_andRandomIv() {
        SecretCipher c = new SecretCipher("seedA");
        String e1 = c.encrypt("비밀번호#1");
        String e2 = c.encrypt("비밀번호#1");
        assertThat(e1).startsWith("enc1:").isNotEqualTo(e2);
        assertThat(c.decrypt(e1)).isEqualTo("비밀번호#1");
        assertThat(c.encrypt("")).isEmpty();
        assertThat(c.decrypt("")).isEmpty();
    }

    @Test
    void cipher_otherMachineCannotDecrypt() {
        String e = new SecretCipher("PC1|user").encrypt("x");
        assertThatThrownBy(() -> new SecretCipher("PC2|user").decrypt(e)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void configStore_roundTrip(@TempDir Path dir) throws Exception {
        ConfigStore s = new ConfigStore(dir.resolve("cfg").resolve("ysync.json"));
        assertThat(s.load().dryRun).isTrue();   // 파일 없으면 기본값
        AppConfig c = new AppConfig();
        c.sourceType = SourceDbType.TIBERO;
        c.source.url = "jdbc:tibero:thin:@h:8629:db";
        c.source.passwordEnc = new SecretCipher("s").encrypt("pw");
        c.dailyTime = "03:30";
        s.save(c);
        AppConfig r = s.load();
        assertThat(r.sourceType).isEqualTo(SourceDbType.TIBERO);
        assertThat(r.dailyTime).isEqualTo("03:30");
        assertThat(new SecretCipher("s").decrypt(r.source.passwordEnc)).isEqualTo("pw");
        assertThat(java.nio.file.Files.readString(s.path())).doesNotContain("\"pw\"");
    }

    @Test
    void dialect_limitAndProbe() {
        String sel = "SELECT A FROM T ORDER BY A";
        assertThat(SourceDialect.of(SourceDbType.MSSQL).limit(sel, 5)).isEqualTo("SELECT TOP 5 A FROM T ORDER BY A");
        assertThat(SourceDialect.of(SourceDbType.TIBERO).limit(sel, 5)).isEqualTo("SELECT * FROM (" + sel + ") WHERE ROWNUM <= 5");
        assertThat(SourceDialect.of(SourceDbType.ORACLE).probeSql()).isEqualTo("SELECT 1 FROM DUAL");
    }

    @Test
    void values_blankMeansNullOrEmpty() {
        assertThat(Values.blank(null)).isTrue();
        assertThat(Values.blank("")).isTrue();
        assertThat(Values.blank("  ")).isTrue();
        assertThat(Values.trimToNull(" a ")).isEqualTo("a");
        assertThat(Values.nvl("", "d")).isEqualTo("d");
    }

    // ---- 로컬 MSSQL 통합 시험 (test.local.properties 없으면 건너뜀) ----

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

    private static AppConfig.Db db(Properties p, String dbName, SecretCipher c) {
        AppConfig.Db d = new AppConfig.Db();
        d.url = "jdbc:sqlserver://" + p.getProperty("mssql.host") + ":" + p.getProperty("mssql.port")
                + ";databaseName=" + dbName + ";encrypt=false;trustServerCertificate=true";
        d.user = p.getProperty("mssql.user");
        d.passwordEnc = c.encrypt(p.getProperty("mssql.password"));
        return d;
    }

    @Test
    void connectionTester_okAndClassified() {
        Properties p = local();
        Assumptions.assumeTrue(p != null, "test.local.properties 없음");
        SecretCipher c = new SecretCipher("t");
        ConnectionTester t = new ConnectionTester(new DriverLoader(), c);
        String cls = SourceDbType.MSSQL.defaultDriverClass();
        File noDir = new File("no-such-dir");

        assertThat(t.test(noDir, cls, db(p, p.getProperty("mssql.srcDb"), c), "SELECT 1").ok()).isTrue();

        AppConfig.Db bad = db(p, p.getProperty("mssql.srcDb"), c);
        bad.passwordEnc = c.encrypt("wrong-password");
        assertThat(t.test(noDir, cls, bad, "SELECT 1").category()).isEqualTo(ConnectionTester.Category.AUTH);

        AppConfig.Db down = db(p, "x", c);
        down.url = "jdbc:sqlserver://localhost:1;databaseName=x;encrypt=false;loginTimeout=3";
        assertThat(t.test(noDir, cls, down, "SELECT 1").category()).isEqualTo(ConnectionTester.Category.NETWORK);

        assertThat(t.test(noDir, "no.such.Driver", db(p, "x", c), null).category())
                .isEqualTo(ConnectionTester.Category.DRIVER_MISSING);
    }

    @Test
    void schemaInstaller_idempotent() throws Exception {
        Properties p = local();
        Assumptions.assumeTrue(p != null, "test.local.properties 없음");
        SecretCipher c = new SecretCipher("t");
        AppConfig.Db d = db(p, p.getProperty("mssql.tgtDb"), c);
        try (Connection con = new DriverLoader().connect(new File("no-such-dir"), SourceDbType.MSSQL.defaultDriverClass(),
                d.url, d.user, c.decrypt(d.passwordEnc))) {
            int first = SchemaInstaller.install(con);
            int second = SchemaInstaller.install(con);
            assertThat(first).isEqualTo(7);
            assertThat(second).isEqualTo(7);   // 이미 있어도 오류 없이 통과
            try (Statement st = con.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM sys.tables WHERE name LIKE 'YS[_]%'")) {
                rs.next();
                assertThat(rs.getInt(1)).isEqualTo(7);
            }
        }
    }
}
