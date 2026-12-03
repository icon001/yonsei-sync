package kr.co.rotex.ysync.infra;

import kr.co.rotex.ysync.core.SourceDbType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JdbcUrlTest {
    @Test
    void roundTrip() {
        for (SourceDbType t : SourceDbType.values()) {
            String url = JdbcUrl.build(t, "127.0.0.1", JdbcUrl.defaultPort(t), "YS_SRC_TEST");
            assertEquals(new JdbcUrl.Parts("127.0.0.1", JdbcUrl.defaultPort(t), "YS_SRC_TEST"), JdbcUrl.parse(t, url), t.name());
        }
    }

    @Test
    void mssqlUrlFormat() {
        assertEquals("jdbc:sqlserver://127.0.0.1:1433;databaseName=YS_SRC_TEST;encrypt=false;trustServerCertificate=true",
                JdbcUrl.build(SourceDbType.MSSQL, "127.0.0.1", 1433, "YS_SRC_TEST"));
    }

    @Test
    void parsesLegacyUrls() {
        assertEquals(new JdbcUrl.Parts("h", 8629, "db"), JdbcUrl.parse(SourceDbType.TIBERO, "jdbc:tibero:thin:@h:8629:db"));
        assertEquals(new JdbcUrl.Parts("srv", 1433, "x"), JdbcUrl.parse(SourceDbType.MSSQL, "jdbc:sqlserver://srv;databaseName=x"));
        assertNull(JdbcUrl.parse(SourceDbType.MSSQL, ""));
    }
}
