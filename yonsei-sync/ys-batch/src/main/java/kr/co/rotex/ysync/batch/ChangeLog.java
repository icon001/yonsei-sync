package kr.co.rotex.ysync.batch;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

/** 변경 내용을 로그 파일(INFO)과 YS_SYNC_CHANGE 테이블에 남긴다. */
final class ChangeLog {
    private static final Logger log = LoggerFactory.getLogger("ysync.change");

    private ChangeLog() { }

    /** @param logCon 자동 커밋 연결(관리 테이블용) */
    static void write(Connection logCon, long logId, List<Change> list, boolean dry) {
        for (Change ch : list) {
            log.info("{}변경 {} [{}/{}] {}", dry ? "[시험모드] " : "", ch.key(), ch.target(), ch.action(), ch.detail());
            try (PreparedStatement ps = logCon.prepareStatement(
                    "INSERT INTO YS_SYNC_CHANGE (LOG_ID,SRC_KEY,TARGET,ACTION,DETAIL) VALUES (?,?,?,?,?)")) {
                ps.setLong(1, logId);
                ps.setString(2, cut(ch.key() == null ? null : ch.key().trim(), 40));
                ps.setString(3, ch.target());
                ps.setString(4, ch.action());
                ps.setString(5, cut(ch.detail(), 1000));
                ps.executeUpdate();
            } catch (SQLException e) {
                log.warn("YS_SYNC_CHANGE 기록 실패: {}", ch.key(), e);
            }
        }
    }

    static String cut(String s, int n) { return s == null ? null : s.length() <= n ? s : s.substring(0, n); }
}
