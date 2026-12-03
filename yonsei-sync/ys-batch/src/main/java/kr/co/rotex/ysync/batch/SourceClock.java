package kr.co.rotex.ysync.batch;

import kr.co.rotex.ysync.core.SourceDbType;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.format.DateTimeFormatter;

/**
 * 소스 DB의 현재 시각에서 일정 초를 뺀 "읽기 상한" 시각(yyyyMMddHHmmss).
 * 현재 시각까지 읽으면 SELECT 이후 같은 초에 들어오는 행을 놓칠 수 있으므로, 안전 여유를 두고 그 이전 변경분만 읽는다.
 * 앱 서버가 아니라 소스 DB의 시계를 쓴다(M_UPDT/Y_UPDT가 DB 시각으로 기록되므로).
 */
final class SourceClock {
    static final int SAFETY_SECONDS = 5;
    private static final DateTimeFormatter TS14 = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private SourceClock() { }

    static String cutoff(Connection src, SourceDbType type) throws SQLException {
        String sql = type == SourceDbType.MSSQL ? "SELECT GETDATE()" : "SELECT SYSDATE FROM DUAL";
        try (Statement st = src.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getTimestamp(1).toLocalDateTime().minusSeconds(SAFETY_SECONDS).format(TS14);
        }
    }
}
