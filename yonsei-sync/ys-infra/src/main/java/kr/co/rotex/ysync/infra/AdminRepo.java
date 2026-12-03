package kr.co.rotex.ysync.infra;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** 관리 화면용 조회/정리 쿼리(타깃 MSSQL의 YS_* 테이블). 화면은 이 클래스만 통해 DB를 읽는다. */
public final class AdminRepo {
    public static final String[] LOG_COLUMNS = {"번호", "종료 시각", "작업", "읽음", "성공", "오류", "건너뜀", "시험", "메시지"};
    public static final String[] ERROR_COLUMNS = {"번호", "발생 시각", "작업", "대상 키", "오류 코드", "내용"};
    public static final String[] CHANGE_COLUMNS = {"번호", "시각", "작업", "사번/학번", "대상", "구분", "변경 내용"};
    public static final String[] PENDING_COLUMNS = {"번호", "등록 시각", "사번", "구분", "사유", "재시도", "내용"};

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_ROWS = 5000;

    private AdminRepo() { }

    /** 최근 연동 이력. job이 비어 있지 않으면 해당 작업만. */
    public static List<Object[]> logs(Connection con, String job, int limit) throws SQLException {
        String where = job == null || job.isBlank() ? "" : "WHERE JOB_NAME=? ";
        String sql = "SELECT TOP " + clamp(limit) + " LOG_ID,FINISHED_AT,JOB_NAME,READ_CNT,OK_CNT,ERR_CNT,SKIP_CNT,DRY_RUN,MESSAGE "
                + "FROM YS_SYNC_LOG " + where + "ORDER BY LOG_ID DESC";
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            if (!where.isEmpty()) ps.setString(1, job);
            return rows(ps);
        }
    }

    /** 오류 목록(최신순). 작업명은 같은 실행의 YS_SYNC_LOG에서 가져온다. */
    public static List<Object[]> errors(Connection con, int limit) throws SQLException {
        String sql = "SELECT TOP " + clamp(limit) + " e.ERR_ID,e.CREATED_AT,l.JOB_NAME,e.SRC_KEY,e.ERR_CODE,e.MESSAGE "
                + "FROM YS_SYNC_ERROR e LEFT JOIN YS_SYNC_LOG l ON l.LOG_ID=e.LOG_ID ORDER BY e.ERR_ID DESC";
        try (PreparedStatement ps = con.prepareStatement(sql)) { return rows(ps); }
    }

    /** 변경내역(최신순). key가 비어 있지 않으면 해당 사번만, job이 비어 있지 않으면 해당 작업만. */
    public static List<Object[]> changes(Connection con, String job, String key, int limit) throws SQLException {
        StringBuilder w = new StringBuilder();
        if (job != null && !job.isBlank()) w.append(" AND l.JOB_NAME=?");
        if (key != null && !key.isBlank()) w.append(" AND g.SRC_KEY=?");
        String sql = "SELECT TOP " + clamp(limit) + " g.CHG_ID,g.CREATED_AT,l.JOB_NAME,g.SRC_KEY,g.TARGET,g.ACTION,g.DETAIL "
                + "FROM YS_SYNC_CHANGE g LEFT JOIN YS_SYNC_LOG l ON l.LOG_ID=g.LOG_ID WHERE 1=1" + w + " ORDER BY g.CHG_ID DESC";
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            int i = 1;
            if (job != null && !job.isBlank()) ps.setString(i++, job);
            if (key != null && !key.isBlank()) ps.setString(i, key.trim());
            return rows(ps);
        }
    }

    /** 보류 목록(최신순). */
    public static List<Object[]> pending(Connection con, int limit) throws SQLException {
        String sql = "SELECT TOP " + clamp(limit) + " PEND_ID,CREATED_AT,EM_CODE,SOURCE,REASON,RETRY_CNT,PAYLOAD "
                + "FROM YS_PENDING ORDER BY PEND_ID DESC";
        try (PreparedStatement ps = con.prepareStatement(sql)) { return rows(ps); }
    }

    public static int errorCount(Connection con) throws SQLException { return count(con, "YS_SYNC_ERROR"); }

    public static int pendingCount(Connection con) throws SQLException { return count(con, "YS_PENDING"); }

    public static int deleteErrors(Connection con, List<Long> ids) throws SQLException { return delete(con, "YS_SYNC_ERROR", "ERR_ID", ids); }

    public static int deletePending(Connection con, List<Long> ids) throws SQLException { return delete(con, "YS_PENDING", "PEND_ID", ids); }

    public static int clearErrors(Connection con) throws SQLException { return exec(con, "DELETE FROM YS_SYNC_ERROR"); }

    // ---- 내부

    private static int clamp(int n) { return Math.max(1, Math.min(n, MAX_ROWS)); }

    private static int count(Connection con, String table) throws SQLException {
        try (PreparedStatement ps = con.prepareStatement("SELECT COUNT(*) FROM " + table); ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static int exec(Connection con, String sql) throws SQLException {
        try (PreparedStatement ps = con.prepareStatement(sql)) { return ps.executeUpdate(); }
    }

    private static int delete(Connection con, String table, String idCol, List<Long> ids) throws SQLException {
        if (ids == null || ids.isEmpty()) return 0;
        int n = 0;
        try (PreparedStatement ps = con.prepareStatement("DELETE FROM " + table + " WHERE " + idCol + "=?")) {
            for (Long id : ids) { ps.setLong(1, id); n += ps.executeUpdate(); }
        }
        return n;
    }

    private static List<Object[]> rows(PreparedStatement ps) throws SQLException {
        List<Object[]> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            ResultSetMetaData md = rs.getMetaData();
            int n = md.getColumnCount();
            while (rs.next()) {
                Object[] row = new Object[n];
                for (int i = 0; i < n; i++) {
                    Object v = rs.getObject(i + 1);
                    if (v instanceof Timestamp t) v = t.toLocalDateTime().format(TS);
                    else if (v instanceof Boolean b) v = b ? "예" : "";
                    row[i] = v;
                }
                out.add(row);
            }
        }
        return out;
    }
}
