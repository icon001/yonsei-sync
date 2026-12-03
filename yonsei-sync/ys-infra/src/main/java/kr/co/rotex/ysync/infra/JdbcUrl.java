package kr.co.rotex.ysync.infra;

import kr.co.rotex.ysync.core.SourceDbType;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** HOST/PORT/DB명 ↔ JDBC URL 변환. 화면은 호스트·포트·DB명을 입력받고, 접속은 조립된 URL을 쓴다. */
public final class JdbcUrl {
    public record Parts(String host, int port, String database) { }

    private static final Pattern MSSQL = Pattern.compile("(?i)^jdbc:sqlserver://([^:;/\\\\]+)(?::(\\d+))?(.*)$");
    private static final Pattern DB_PROP = Pattern.compile("(?i)(?:databaseName|database)\\s*=\\s*([^;]+)");
    private static final Pattern ORA = Pattern.compile("^jdbc:(?:tibero:thin|oracle:thin):@(?://)?([^:/]+):(\\d+)[:/](.+)$");

    private JdbcUrl() { }

    public static int defaultPort(SourceDbType t) {
        return switch (t) { case MSSQL -> 1433; case TIBERO -> 8629; case ORACLE -> 1521; };
    }

    /** MSSQL은 시험 환경 호환을 위해 encrypt=false, trustServerCertificate=true를 붙인다. */
    public static String build(SourceDbType t, String host, int port, String db) {
        String h = host.trim(), d = db.trim();
        return switch (t) {
            case MSSQL -> "jdbc:sqlserver://" + h + ":" + port + ";databaseName=" + d + ";encrypt=false;trustServerCertificate=true";
            case TIBERO -> "jdbc:tibero:thin:@" + h + ":" + port + ":" + d;
            case ORACLE -> "jdbc:oracle:thin:@//" + h + ":" + port + "/" + d;
        };
    }

    /** 기존 URL에서 호스트/포트/DB명을 추출한다. 해석하지 못하면 null. */
    public static Parts parse(SourceDbType t, String url) {
        if (url == null || url.isBlank()) return null;
        String u = url.trim();
        if (t == SourceDbType.MSSQL) {
            Matcher m = MSSQL.matcher(u);
            if (!m.matches()) return null;
            Matcher d = DB_PROP.matcher(m.group(3));
            return new Parts(m.group(1), m.group(2) == null ? 1433 : Integer.parseInt(m.group(2)), d.find() ? d.group(1).trim() : "");
        }
        Matcher m = ORA.matcher(u);
        return m.matches() ? new Parts(m.group(1), Integer.parseInt(m.group(2)), m.group(3)) : null;
    }
}
