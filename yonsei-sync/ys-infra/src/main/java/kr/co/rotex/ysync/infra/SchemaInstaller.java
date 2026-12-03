package kr.co.rotex.ysync.infra;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/** 타깃 DB에 YS_* 관리 테이블을 멱등 생성한다. 기존 ZTBMS 테이블은 건드리지 않는다. */
public final class SchemaInstaller {
    private SchemaInstaller() {}

    /** @return 실행한 문장 수 */
    public static int install(Connection target) throws SQLException, IOException {
        String ddl;
        try (InputStream in = SchemaInstaller.class.getResourceAsStream("/ddl/ys_schema.sql")) {
            if (in == null) throw new IOException("ys_schema.sql 리소스 없음");
            ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        int n = 0;
        boolean old = target.getAutoCommit();
        target.setAutoCommit(true);
        try (Statement st = target.createStatement()) {
            for (String part : ddl.split(";;")) {
                String s = part.replaceAll("(?m)^--.*$", "").trim();
                if (s.isEmpty()) continue;
                st.execute(s);
                n++;
            }
        } finally {
            target.setAutoCommit(old);
        }
        return n;
    }
}
