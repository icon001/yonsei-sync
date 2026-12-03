package kr.co.rotex.ysync.infra;

import java.io.File;
import java.net.ConnectException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;

/** 접속 테스트: 실패 원인을 드라이버/네트워크/인증/기타로 분류해 사용자용 메시지로 돌려준다. */
public final class ConnectionTester {
    public enum Category { OK, DRIVER_MISSING, NETWORK, AUTH, OTHER }

    public record Result(Category category, String message, long millis) {
        public boolean ok() { return category == Category.OK; }
    }

    private final DriverLoader loader;
    private final SecretCipher cipher;

    public ConnectionTester(DriverLoader l, SecretCipher c) {
        this.loader = l;
        this.cipher = c;
    }

    public Result test(File driverDir, String driverClass, AppConfig.Db db, String probeSql) {
        long t0 = System.currentTimeMillis();
        try (Connection c = loader.connect(driverDir, driverClass, db.url, db.user, cipher.decrypt(db.passwordEnc));
             Statement st = c.createStatement()) {
            if (probeSql != null) st.execute(probeSql);
            return new Result(Category.OK, "접속 성공", System.currentTimeMillis() - t0);
        } catch (DriverLoader.DriverNotFoundException e) {
            return fail(Category.DRIVER_MISSING, e.getMessage(), t0);
        } catch (SQLException e) {
            return fail(classify(e), e.getMessage(), t0);
        } catch (Exception e) {
            return fail(Category.OTHER, e.getMessage(), t0);
        }
    }

    static Category classify(SQLException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ConnectException) return Category.NETWORK;
        }
        String m = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
        if (m.contains("login failed") || m.contains("invalid username") || m.contains("password")
                || m.contains("로그인") || "28000".equals(e.getSQLState())) return Category.AUTH;
        if (m.contains("tcp/ip") || m.contains("connect") || m.contains("timed out") || m.contains("unknownhost"))
            return Category.NETWORK;
        return Category.OTHER;
    }

    private static Result fail(Category c, String msg, long t0) {
        return new Result(c, msg == null ? c.name() : msg, System.currentTimeMillis() - t0);
    }
}
