package kr.co.rotex.ysync.batch;

import kr.co.rotex.ysync.core.JobKind;
import kr.co.rotex.ysync.core.JobResult;
import kr.co.rotex.ysync.core.MemberRow;
import kr.co.rotex.ysync.core.MemberRules;
import kr.co.rotex.ysync.core.Values;
import kr.co.rotex.ysync.infra.AppConfig;
import kr.co.rotex.ysync.infra.DbConnector;
import kr.co.rotex.ysync.infra.SchemaInstaller;
import kr.co.rotex.ysync.infra.SourceDialect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.Charset;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Savepoint;
import java.util.ArrayList;
import java.util.List;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Y_MEMBER 일배치. 소스 뷰를 증분 조회(Y_UPDT &gt;= 마지막 키)하여 TB_COMPANY/TB_POSI/TB_EMPLOYEE에 반영한다.
 * 변경 감지는 행 해시(YS_MEMBER_HASH), 중복 키는 전부 오류로 격리, 시험 모드는 한 트랜잭션으로 처리 후 롤백한다.
 */
public final class MemberDailyJob implements Job {
    private static final Logger log = LoggerFactory.getLogger(MemberDailyJob.class);

    /** "Y_CAMPUS = 1" 형태의 조건식(캠퍼스 설정이 비어 있으면 빈 문자열). 일배치·카드 연동이 함께 쓴다. */
    static String campusCondition(AppConfig c) {
        String v = c.campus == null ? "" : c.campus.trim();
        if (v.isEmpty()) return "";
        return "Y_CAMPUS = " + (v.matches("\\d+") ? v : "'" + v.replace("'", "''") + "'");
    }
    private static final Charset DB_CS = Charset.forName("MS949");
    private static final Pattern IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final DateTimeFormatter TS14 = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final String OPERATOR = "YSYNC";
    private static final String NO_UPDT = "00000000000000";

    private final Supplier<AppConfig> cfg;
    private final DbConnector db;

    public MemberDailyJob(Supplier<AppConfig> cfg, DbConnector db) {
        this.cfg = cfg;
        this.db = db;
    }

    @Override public JobKind kind() { return JobKind.MEMBER_DAILY; }

    @Override
    public JobResult run() { return doRun(false); }

    /** Y_MEMBER 전체를 증분 기준 없이 다시 읽는다(이미 반영된 것은 해시가 같으면 무변경으로 처리). */
    @Override
    public JobResult runFull() { return doRun(true); }

    private JobResult doRun(boolean full) {
        AppConfig c = cfg.get();
        LocalDateTime start = LocalDateTime.now();
        if (!IDENT.matcher(c.memberKeyColumn).matches())
            return fail(start, "memberKeyColumn 형식 오류: " + c.memberKeyColumn);
        try (Connection logCon = db.openTarget(c)) {
            logCon.setAutoCommit(true);
            SchemaInstaller.install(logCon);
            long logId = startLog(logCon, start, c.dryRun);
            JobResult r;
            try (Connection src = db.openSource(c); Connection work = db.openTarget(c)) {
                r = new Run(c, src, work, logCon, logId, start, full).execute();
            } catch (Exception e) {
                log.error("Y_MEMBER 일배치 실패", e);
                r = fail(start, "실패: " + e.getMessage());
            }
            finishLog(logCon, logId, r, c.dryRun);
            log.info("일배치 종료: 읽음 {}건, 반영 {}건, 오류 {}건 - {}", r.read(), r.ok(), r.error(), r.message());
            return r;
        } catch (Exception e) {
            log.error("Y_MEMBER 일배치: 타깃 접속/준비 실패", e);
            return fail(start, "타깃 DB 오류: " + e.getMessage());
        }
    }

    private JobResult fail(LocalDateTime start, String msg) {
        return new JobResult(kind(), start, LocalDateTime.now(), 0, 0, 1, 0, msg);
    }

    // ---------------------------------------------------------------- 로그 테이블

    private long startLog(Connection logCon, LocalDateTime start, boolean dry) throws SQLException {
        try (PreparedStatement ps = logCon.prepareStatement(
                "INSERT INTO YS_SYNC_LOG (JOB_NAME,STARTED_AT,DRY_RUN) VALUES (?,?,?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, kind().name());
            ps.setTimestamp(2, Timestamp.valueOf(start));
            ps.setBoolean(3, dry);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) { rs.next(); return rs.getLong(1); }
        }
    }

    private void finishLog(Connection logCon, long logId, JobResult r, boolean dry) {
        try (PreparedStatement ps = logCon.prepareStatement(
                "UPDATE YS_SYNC_LOG SET FINISHED_AT=GETDATE(),READ_CNT=?,OK_CNT=?,ERR_CNT=?,SKIP_CNT=?,DRY_RUN=?,MESSAGE=? WHERE LOG_ID=?")) {
            ps.setInt(1, r.read());
            ps.setInt(2, r.ok());
            ps.setInt(3, r.error());
            ps.setInt(4, r.skipped());
            ps.setBoolean(5, dry);
            ps.setString(6, cut(r.message(), 500));
            ps.setLong(7, logId);
            ps.executeUpdate();
        } catch (SQLException e) {
            log.warn("YS_SYNC_LOG 종료 기록 실패", e);
        }
    }

    private static String cut(String s, int n) { return s == null ? null : s.length() <= n ? s : s.substring(0, n); }

    // ---------------------------------------------------------------- 1회 실행

    private final class Run {
        final AppConfig c;
        final Connection src, work, logCon;
        final long logId;
        final LocalDateTime start;

        int read, inserted, updated, unchanged, errors, warnings, purged, skippedRetired;
        String minErrUpdt, maxUpdt;

        final boolean full;

        Run(AppConfig c, Connection src, Connection work, Connection logCon, long logId, LocalDateTime start, boolean full) {
            this.full = full;
            this.c = c;
            this.src = src;
            this.work = work;
            this.logCon = logCon;
            this.logId = logId;
            this.start = start;
        }

        JobResult execute() throws Exception {
            String stored = readState();
            String lastKey = full ? null : stored;   // 전체실행은 처음부터 읽는다(저장된 기준 시각은 뒤로 가지 않음)
            String cutoff = SourceClock.cutoff(src, c.sourceType);   // 소스 DB 현재 시각 - 5초 이전까지만 읽는다
            Set<String> dupKeys = loadDuplicateKeys();
            work.setAutoCommit(false);
            if (!c.dryRun) {   // 근무구분(TB_WORKGUBUN)은 처음 실행할 때 한 번만 맞춘다
                int wgChanged = WorkGubunSetup.ensureOnce(work, c.groupCode);
                work.commit();
                if (wgChanged >= 0) log.info("근무구분(TB_WORKGUBUN) 최초 정비 완료: {}건 변경", wgChanged);
            }
            int inChunk = 0;
            try (MemberApplier applier = new MemberApplier(c, work, DB_CS);
                 PreparedStatement q = src.prepareStatement(memberSql())) {
                q.setFetchSize(1000);
                q.setString(1, lastKey == null ? NO_UPDT : lastKey);
                q.setString(2, cutoff);
                try (ResultSet rs = q.executeQuery()) {
                    while (rs.next()) {
                        MemberRow r = new MemberRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9),
                                rs.getObject(10) == null ? null : rs.getInt(10), rs.getString(11));
                        read++;
                        track(r.updt());
                        Savepoint sp = work.setSavepoint();
                        try {
                            applyRow(r, dupKeys, applier);
                        } catch (SQLException e) {
                            work.rollback(sp);
                            applier.clearCache();
                            error(r, e instanceof OrgCodeMap.OverflowException ? "ORG_CODE_OVERFLOW" : "DB_ERROR", e.getMessage());
                        }
                        if (!c.dryRun && ++inChunk >= Math.max(1, c.batchSize)) { work.commit(); inChunk = 0; }
                    }
                }
            } catch (Exception e) {
                work.rollback();
                throw e;
            }
            if (c.dryRun) work.rollback(); else work.commit();
            if (!c.dryRun) writeState(stored);
            if (!c.dryRun) purgeRetired();
            if (!c.dryRun) purgeOld();
            return new JobResult(kind(), start, LocalDateTime.now(), read, inserted + updated, errors,
                    read - inserted - updated - errors, summary());   // 건너뜀 = 무변경 + 퇴직자 제외 등
        }

        String summary() {
            return (c.dryRun ? "[시험모드·반영 안 함] " : "") + "신규 " + inserted + ", 변경 " + updated + ", 무변경 " + unchanged
                    + ", 오류 " + errors + ", 경고 " + warnings + ", 퇴직자 제외 " + skippedRetired + ", 퇴직만료삭제 " + purged;
        }

        void applyRow(MemberRow r, Set<String> dupKeys, MemberApplier applier) throws SQLException {
            MemberRules.Problem p = MemberRules.validate(r);
            if (p != null) { error(r, p.code(), p.message()); return; }
            String key = r.key().trim();
            if (dupKeys.contains(key)) {
                error(r, "DUP_KEY", "소스에 같은 학번/교번이 2건 이상 존재(모두 보류): " + key);
                return;
            }
            MemberApplier.Result res = applier.apply(r);
            for (MemberApplier.Issue w : applier.warnings) warn(r, w.code(), w.message());
            ChangeLog.write(logCon, logId, applier.changes, c.dryRun);
            switch (res) {
                case INSERTED -> inserted++;
                case UPDATED -> updated++;
                case UNCHANGED -> unchanged++;
                case EXPIRED -> purged++;
                case SKIPPED -> skippedRetired++;
                case INVALID -> error(r, applier.problem.code(), applier.problem.message());
            }
        }

        void track(String updt) {
            if (Values.blank(updt)) return;
            if (maxUpdt == null || updt.compareTo(maxUpdt) > 0) maxUpdt = updt;
        }

        void error(MemberRow r, String code, String msg) {
            errors++;
            if (!Values.blank(r.updt()) && (minErrUpdt == null || r.updt().compareTo(minErrUpdt) < 0)) minErrUpdt = r.updt();
            logProblem(r.key(), code, msg);
        }

        void warn(MemberRow r, String code, String msg) {
            warnings++;
            logProblem(r.key(), code, msg);
        }

        void logProblem(String key, String code, String msg) {
            log.warn("연동 오류/경고 {} {}: {}", key, code, msg);
            try (PreparedStatement ps = logCon.prepareStatement(
                    "INSERT INTO YS_SYNC_ERROR (LOG_ID,SRC_KEY,ERR_CODE,MESSAGE) VALUES (?,?,?,?)")) {
                ps.setLong(1, logId);
                ps.setString(2, cut(key == null ? null : key.trim(), 40));
                ps.setString(3, code);
                ps.setString(4, cut(msg, 500));
                ps.executeUpdate();
            } catch (SQLException e) {
                log.warn("YS_SYNC_ERROR 기록 실패: {} {}", code, key, e);
            }
        }

        /** 연동 대상 캠퍼스 조건(AND로 이어 붙임). 비어 있으면 전체. */
        static String campusFilter(AppConfig c) {
            String v = c.campus == null ? "" : c.campus.trim();
            if (v.isEmpty()) return "";
            return " AND Y_CAMPUS = " + (v.matches("\\d+") ? v : "'" + v.replace("'", "''") + "'");
        }

        static String campusWhere(AppConfig c) {
            String f = campusFilter(c);
            return f.isEmpty() ? "" : " WHERE" + f.substring(4);
        }

        String memberSql() {
            String k = c.memberKeyColumn;
            return "SELECT Y_CAMPUS,Y_LEVEL1,Y_LEVEL1_NAME,Y_LEVEL2,Y_LEVEL2_NAME,Y_GUBUN,Y_GUBUN_NAME,Y_NAME," + k
                    + ",Y_STATUS,Y_UPDT FROM " + c.memberTable + " WHERE ((Y_UPDT >= ? AND Y_UPDT <= ?) OR Y_UPDT IS NULL)" + campusFilter(c) + " ORDER BY Y_UPDT," + k;
        }

        /** 증분 창 밖의 행과도 중복될 수 있으므로 뷰 전체에서 중복 키를 찾는다. */
        Set<String> loadDuplicateKeys() throws SQLException {
            Set<String> s = new HashSet<>();
            String k = c.memberKeyColumn;
            try (Statement st = src.createStatement();
                 ResultSet rs = st.executeQuery("SELECT " + k + " FROM " + c.memberTable + campusWhere(c) + " GROUP BY " + k + " HAVING COUNT(*) > 1")) {
                while (rs.next()) { String v = Values.trimToNull(rs.getString(1)); if (v != null) s.add(v); }
            }
            return s;
        }

        String readState() throws SQLException {
            try (PreparedStatement ps = logCon.prepareStatement("SELECT LAST_KEY FROM YS_JOB_STATE WHERE JOB_NAME=?")) {
                ps.setString(1, kind().name());
                try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Values.trimToNull(rs.getString(1)) : null; }
            }
        }

        /** 오류 행이 다음 실행에서 다시 읽히도록, 오류가 있으면 가장 이른 오류 시각을 기준으로 한다. */
        void writeState(String old) throws SQLException {
            String key = minErrUpdt != null ? minErrUpdt : maxUpdt != null ? maxUpdt : old;
            if (key != null && old != null && key.compareTo(old) < 0) key = old;   // 뒤로 가지 않음
            try (PreparedStatement up = logCon.prepareStatement(
                    "UPDATE YS_JOB_STATE SET LAST_KEY=?,LAST_RUN=GETDATE(),LAST_OK=?,UPDATED_AT=GETDATE() WHERE JOB_NAME=?")) {
                up.setString(1, key);
                up.setBoolean(2, errors == 0);
                up.setString(3, kind().name());
                if (up.executeUpdate() == 0) {
                    try (PreparedStatement in = logCon.prepareStatement(
                            "INSERT INTO YS_JOB_STATE (JOB_NAME,LAST_KEY,LAST_RUN,LAST_OK) VALUES (?,?,GETDATE(),?)")) {
                        in.setString(1, kind().name());
                        in.setString(2, key);
                        in.setBoolean(3, errors == 0);
                        in.executeUpdate();
                    }
                }
            }
        }

        /** 퇴직 후 보관 기간이 지난 연동 구성원(EM_UPDATEOPERATOR='YSYNC', WG_CODE 3·4·6)을 삭제한다. 기존 ZTBMS 사원은 건드리지 않는다. */
        void purgeRetired() throws SQLException {
            if (c.retiredKeepMonths <= 0) return;
            String today = LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd"));
            String before = MemberApplier.expireBefore(c, today);
            List<String> keys = new ArrayList<>();
            try (PreparedStatement ps = work.prepareStatement(
                    "SELECT EM_CODE FROM TB_EMPLOYEE WHERE GROUP_CODE=? AND EM_UPDATEOPERATOR='YSYNC' AND WG_CODE IN (3,4,6) "
                            + "AND EM_RETIREDATE IS NOT NULL AND EM_RETIREDATE<>'' AND EM_RETIREDATE<=?")) {
                ps.setString(1, c.groupCode);
                ps.setString(2, before);
                try (ResultSet rs = ps.executeQuery()) { while (rs.next()) keys.add(rs.getString(1).trim()); }
            }
            if (keys.isEmpty()) return;
            try (MemberApplier ap = new MemberApplier(c, work, DB_CS)) {
                for (String k : keys) {
                    Savepoint sp = work.setSavepoint();
                    try {
                        ap.purge(k);
                        purged++;
                        ChangeLog.write(logCon, logId, List.of(new Change(k, "EMPLOYEE", "DELETE",
                                "퇴직일 " + c.retiredKeepMonths + "개월 경과: 사원·카드 삭제, 카드권한 N/N 변경")), c.dryRun);
                    } catch (SQLException e) {
                        work.rollback(sp);
                        errors++;
                        logProblem(k, "PURGE_FAILED", e.getMessage());
                    }
                }
            }
            work.commit();
        }

        void purgeOld() {
            int days = Math.max(1, c.retentionDays);
            try (PreparedStatement e = logCon.prepareStatement(
                    "DELETE FROM YS_SYNC_ERROR WHERE CREATED_AT < DATEADD(day,-?,GETDATE())");
                 PreparedStatement g = logCon.prepareStatement("DELETE FROM YS_SYNC_CHANGE WHERE CREATED_AT < DATEADD(day,-?,GETDATE())");
                 PreparedStatement l = logCon.prepareStatement(
                         "DELETE FROM YS_SYNC_LOG WHERE STARTED_AT < DATEADD(day,-?,GETDATE())")) {
                e.setInt(1, days);
                e.executeUpdate();
                g.setInt(1, days);
                g.executeUpdate();
                l.setInt(1, days);
                l.executeUpdate();
            } catch (SQLException ex) {
                log.warn("오래된 로그 정리 실패", ex);
            }
        }
    }
}
