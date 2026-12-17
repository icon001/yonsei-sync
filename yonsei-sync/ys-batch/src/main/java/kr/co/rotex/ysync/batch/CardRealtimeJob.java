package kr.co.rotex.ysync.batch;

import kr.co.rotex.ysync.core.CardRow;
import kr.co.rotex.ysync.core.CardRules;
import kr.co.rotex.ysync.core.JobKind;
import kr.co.rotex.ysync.core.JobResult;
import kr.co.rotex.ysync.core.MemberRow;
import kr.co.rotex.ysync.core.MemberRules;
import kr.co.rotex.ysync.core.Values;
import kr.co.rotex.ysync.infra.AppConfig;
import kr.co.rotex.ysync.infra.DbConnector;
import kr.co.rotex.ysync.infra.SchemaInstaller;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.Charset;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Y_MCARDTYPE 실시간 폴링. M_UPDT 증분으로 카드 활성/분실/정지/전환을 TB_CARD·TB_DEVICECARDNO에 반영한다.
 * 구성원이 아직 없으면 YS_PENDING에 보류했다가 구성원이 생기면 자동 재처리한다.
 * 폴링 주기가 짧으므로 접속을 재사용하고, 변경이 있을 때만 YS_SYNC_LOG를 남긴다.
 */
public final class CardRealtimeJob implements Job {
    private static final Logger log = LoggerFactory.getLogger(CardRealtimeJob.class);
    private static final DateTimeFormatter TS14 = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final String OPERATOR = "YSYNC";
    private static final Charset DB_CS = Charset.forName("MS949");
    /** TB_CARD.CA_CARDTYPE 등록상태 값(기존 ZTBMS 규칙). */
    static final String STATE_REG = "1", STATE_STOP = "3";
    private static final String NO_UPDT = "00000000000000";
    private static final int PENDING_BATCH = 200;
    private static final int DB_RETRY_MAX = 3;

    private enum Outcome { CHANGED, UNCHANGED, PENDING, ERROR }

    private final Supplier<AppConfig> cfg;
    private final DbConnector db;

    // 폴링 사이에 유지되는 상태
    private Connection src, work, logCon;
    private String signature;
    private boolean schemaReady;
    private String dryCursor;
    private Set<String> seen = new HashSet<>();            // 경계 시각(마지막 키)에서 이미 처리한 행
    private final Map<String, Integer> dbFail = new HashMap<>();
    private String lastErr;

    public CardRealtimeJob(Supplier<AppConfig> cfg, DbConnector db) {
        this.cfg = cfg;
        this.db = db;
    }

    @Override public JobKind kind() { return JobKind.CARD_REALTIME; }

    @Override
    public JobResult run() { return doRun(false); }

    /** Y_MCARDTYPE 전체를 증분 기준 없이 다시 연동한다(이미 반영된 것은 무변경으로 처리). */
    @Override
    public JobResult runFull() { return doRun(true); }

    private JobResult doRun(boolean full) {
        AppConfig c = cfg.get();
        LocalDateTime start = LocalDateTime.now();
        try {
            ensure(c);
            JobResult r = new Run(c, start, full).execute();
            lastErr = null;
            if (r.ok() > 0 || r.error() > 0) log.info("카드 실시간: 반영 {}건, 오류 {}건 - {}", r.ok(), r.error(), r.message());
            return r;
        } catch (Exception e) {
            closeAll();
            String m = String.valueOf(e.getMessage());
            if (!m.equals(lastErr)) log.error("Y_MCARDTYPE 폴링 실패", e); else log.debug("Y_MCARDTYPE 폴링 실패(반복): {}", m);
            lastErr = m;
            return new JobResult(kind(), start, LocalDateTime.now(), 0, 0, 1, 0, "실패: " + m);
        }
    }

    // ---------------------------------------------------------------- 접속 재사용

    private void ensure(AppConfig c) throws Exception {
        String sig = c.source.url + "|" + c.source.user + "|" + c.source.passwordEnc + "|" + c.sourceType
                + "|" + c.target.url + "|" + c.target.user + "|" + c.target.passwordEnc;
        if (!sig.equals(signature)) { closeAll(); schemaReady = false; }
        if (src == null || !src.isValid(2)) { quiet(src); src = db.openSource(c); }
        if (work == null || !work.isValid(2)) { quiet(work); work = db.openTarget(c); }
        if (logCon == null || !logCon.isValid(2)) { quiet(logCon); logCon = db.openTarget(c); logCon.setAutoCommit(true); }
        signature = sig;
        if (!schemaReady) { SchemaInstaller.install(logCon); schemaReady = true; }
    }

    private void closeAll() { quiet(src); quiet(work); quiet(logCon); src = work = logCon = null; signature = null; }

    private static void quiet(Connection c) { if (c != null) try { c.close(); } catch (Exception ignore) { } }

    private static String cut(String s, int n) { return s == null ? null : s.length() <= n ? s : s.substring(0, n); }

    // ---------------------------------------------------------------- 1회 폴링

    private record Problem(String key, String code, String msg) {}

    private final class Run {
        final AppConfig c;
        final LocalDateTime start;
        final List<Problem> problems = new ArrayList<>();
        final List<CardRow> done = new ArrayList<>();
        final List<Change> changes = new ArrayList<>();   // 확정된 변경 내용
        final List<Change> cur = new ArrayList<>();       // 카드 1건 처리 중 변경 내용(성공 시에만 changes로 옮김)
        int read, changed, unchanged, pending, errors, retried, members;
        MemberApplier applier;
        String maxUpdt, hold, cutoff;
        final boolean full;

        Run(AppConfig c, LocalDateTime start, boolean full) { this.c = c; this.start = start; this.full = full; }

        JobResult execute() throws Exception {
            String stored = c.dryRun ? dryCursor : readState();
            String old = full ? null : stored;      // 전체실행은 처음부터 읽는다
            if (full) seen = new HashSet<>();
            cutoff = SourceClock.cutoff(src, c.sourceType);   // 소스 DB 현재 시각 - 5초 이전까지만 읽는다
            if (stored != null && stored.compareTo(cutoff) > 0) {
                // 저장된 기준 시각이 소스 DB 현재 시각보다 미래이면 그 뒤 변경분을 영원히 읽지 못하므로 처음부터 다시 읽는다.
                log.warn("카드 실시간 기준 시각({})이 소스 DB 시각({})보다 미래입니다. 처음부터 다시 읽습니다.", stored, cutoff);
                stored = null;
                old = null;
            }
            work.setAutoCommit(false);
            try {
                if (!c.dryRun) {   // 근무구분(TB_WORKGUBUN): 처음 실행할 때 한 번만(일배치와 공통)
                    int wg = WorkGubunSetup.ensureOnce(work, c.groupCode);
                    work.commit();
                    if (wg >= 0) log.info("근무구분(TB_WORKGUBUN) 최초 정비 완료: {}건 변경", wg);
                }
                retryPending();
                readSource(old);
                if (c.dryRun) work.rollback(); else work.commit();
            } catch (Exception e) {
                work.rollback();
                throw e;
            } finally {
                if (applier != null) applier.close();
            }
            String newKey = hold != null ? hold : maxUpdt != null ? maxUpdt : stored;
            if (stored != null && newKey != null && newKey.compareTo(stored) < 0) newKey = stored;   // 뒤로 가지 않음
            Set<String> ns = new HashSet<>();
            if (newKey != null && newKey.equals(stored) && !full) ns.addAll(seen);
            for (CardRow r : done) if (newKey != null && newKey.equals(r.updt())) ns.add(r.fingerprint());
            seen = ns;
            if (newKey != null && !newKey.equals(stored)) {
                if (c.dryRun) dryCursor = newKey; else writeState(newKey);
            }
            JobResult res = new JobResult(kind(), start, LocalDateTime.now(),
                    changed + retried + errors + unchanged + pending,   // 읽음에는 이번에 다시 처리한 보류 건도 포함(= 성공 + 오류 + 건너뜀)
                    changed + retried, errors, unchanged + pending, summary());
            if (changed + retried + errors + pending > 0 || !changes.isEmpty()) writeLog(res);
            return res;
        }

        String summary() {
            if (read == 0 && retried == 0) return "변경 없음";
            return (c.dryRun ? "[시험모드·반영 안 함] " : "") + "반영 " + changed + ", 구성원 갱신 " + members + ", 무변경 " + unchanged
                    + ", 보류 " + pending + ", 보류 재처리 " + retried + ", 오류 " + errors;
        }

        // ---- 소스 읽기

        /**
         * 서울 등 연동 대상 캠퍼스의 구성원 카드만 읽는 조건. 주인이 Y_MEMBER에 없는 카드는 캠퍼스를 알 수 없으므로 그대로 읽는다(보류 처리).
         * JOIN 대신 EXISTS를 써서 Y_MEMBER에 키가 중복돼도 카드 행이 늘어나지 않게 한다.
         */
        String campusFilter() {
            String cond = MemberDailyJob.campusCondition(c);
            if (cond.isEmpty()) return "";
            String k = c.memberKeyColumn, t = c.memberTable;
            return " AND (EXISTS (SELECT 1 FROM " + t + " m WHERE m." + k + " = " + c.cardTable + ".M_KEY AND m." + cond + ")"
                    + " OR NOT EXISTS (SELECT 1 FROM " + t + " m2 WHERE m2." + k + " = " + c.cardTable + ".M_KEY))";
        }

        void readSource(String old) throws SQLException {
            try (PreparedStatement q = src.prepareStatement(
                    "SELECT M_KEY,M_CARDTYPE,M_AUTHTYPE,M_CARDCNT,M_CARDNO,M_CARDSTOP,M_UPDT FROM " + c.cardTable + " "
                            + "WHERE M_UPDT >= ? AND M_UPDT <= ?" + campusFilter() + " ORDER BY M_UPDT, M_KEY")) {
                q.setFetchSize(1000);
                q.setString(1, old == null ? NO_UPDT : old);
                q.setString(2, cutoff);
                int inChunk = 0;
                try (ResultSet rs = q.executeQuery()) {
                    while (rs.next()) {
                        CardRow r = new CardRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                                rs.getString(5), rs.getString(6), rs.getString(7));
                        read++;
                        if (!Values.blank(r.updt()) && (maxUpdt == null || r.updt().compareTo(maxUpdt) > 0)) maxUpdt = r.updt();
                        String fp = r.fingerprint();
                        if (seen.contains(fp)) { unchanged++; continue; }
                        Savepoint sp = work.setSavepoint();
                        try {
                            count(applyCard(r));
                            done.add(r);
                        } catch (SQLException e) {
                            work.rollback(sp);
                            if (applier != null) applier.clearCache();
                            errors++;
                            problems.add(new Problem(r.key(), "DB_ERROR", e.getMessage()));
                            // 일시 오류는 다음 폴링에서 재시도하고, 반복되면 포기하고 넘어간다.
                            if (dbFail.merge(fp, 1, Integer::sum) < DB_RETRY_MAX) {
                                if (!Values.blank(r.updt()) && (hold == null || r.updt().compareTo(hold) < 0)) hold = r.updt();
                            } else {
                                dbFail.remove(fp);
                                done.add(r);
                            }
                        }
                        if (!c.dryRun && ++inChunk >= Math.max(1, c.batchSize)) { work.commit(); inChunk = 0; }
                    }
                }
            }
        }

        void count(Outcome o) {
            switch (o) {
                case CHANGED -> changed++;
                case UNCHANGED -> unchanged++;
                case PENDING -> pending++;
                case ERROR -> errors++;
            }
        }

        // ---- 보류 재처리: 구성원이 생긴 건만 꺼낸다(변경 없으면 쿼리 1회로 끝)

        void retryPending() throws SQLException {
            List<long[]> ids = new ArrayList<>();
            List<String> payloads = new ArrayList<>();
            try (PreparedStatement ps = work.prepareStatement(
                    "SELECT TOP " + PENDING_BATCH + " PEND_ID,PAYLOAD FROM YS_PENDING p WHERE SOURCE='CARD' AND EXISTS "
                            + "(SELECT 1 FROM TB_EMPLOYEE e WHERE e.GROUP_CODE=? AND e.EM_CODE=p.EM_CODE) ORDER BY PEND_ID")) {
                ps.setString(1, c.groupCode);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) { ids.add(new long[]{rs.getLong(1)}); payloads.add(rs.getString(2)); }
                }
            }
            for (int i = 0; i < ids.size(); i++) {
                Savepoint sp = work.setSavepoint();
                try {
                    CardRow r = CardRow.fromPayload(payloads.get(i));
                    Outcome o = applyCard(r);
                    if (o == Outcome.PENDING) continue;
                    if (o == Outcome.CHANGED) retried++; else if (o == Outcome.ERROR) errors++;
                    try (PreparedStatement d = work.prepareStatement("DELETE FROM YS_PENDING WHERE PEND_ID=?")) {
                        d.setLong(1, ids.get(i)[0]);
                        d.executeUpdate();
                    }
                } catch (SQLException | IllegalArgumentException e) {
                    work.rollback(sp);
                    if (applier != null) applier.clearCache();
                    errors++;
                    problems.add(new Problem("PEND#" + ids.get(i)[0], "PENDING_RETRY_FAIL", e.getMessage()));
                }
            }
        }

        // ---- 카드 1건 반영

        Outcome applyCard(CardRow r) throws SQLException {
            cur.clear();
            int membersBefore = members;
            Outcome o = applyCard0(r);
            // 카드는 그대로여도 이 행으로 사원정보가 반영됐으면 성공으로 센다.
            if (o == Outcome.UNCHANGED && members > membersBefore) o = Outcome.CHANGED;
            changes.addAll(cur);
            return o;
        }

        Outcome applyCard0(CardRow r) throws SQLException {
            MemberRules.Problem p = CardRules.validate(r);
            if (p != null) { problems.add(new Problem(r.key(), p.code(), p.message())); return Outcome.ERROR; }
            String key = r.key().trim();
            if (syncMember(key)) return Outcome.UNCHANGED;   // 사원정보에 없는 퇴직자의 카드는 처리하지 않는다(보류도 만들지 않음)

            String company = null, posi = null;
            boolean found = false;
            try (PreparedStatement ps = work.prepareStatement(
                    "SELECT CO_COMPANYCODE,PO_POSICODE FROM TB_EMPLOYEE WHERE GROUP_CODE=? AND EM_CODE=?")) {
                ps.setString(1, c.groupCode);
                ps.setString(2, key);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) { found = true; company = rs.getString(1); posi = rs.getString(2); }
                }
            }
            if (!found) {
                addPending(r, key);
                cur.add(new Change(key, "CARD", "PENDING", "사원정보에 없어 보류: M_CARDNO=" + Values.nvl(r.cardNo(), "").trim()));
                return Outcome.PENDING;
            }

            // 카드번호: 모바일·RF 모두 M_CARDNO로 온다. 모바일은 그대로, RF는 앞 8자리 + '*' 8자리.
            CardRules.Built built = CardRules.cardNo(r);
            if (built.problem() != null) {
                problems.add(new Problem(r.key(), built.problem().code(), built.problem().message()));
                return Outcome.ERROR;
            }
            String cardNo = built.no();

            // CA_CARDTYPE: M_CARDSTOP이 0이면 정상(1), 그 외(분실·정지)는 3. 구성원 퇴직·휴직 여부와는 무관하다.
            String state = "0".equals(CardRules.stop(r)) ? STATE_REG : STATE_STOP;
            String gubun = CardRules.gubun(r);
            String now = LocalDateTime.now().format(TS14);

            String owner = null, oldState = null, oldGubun = null, oldCompany = null;
            boolean exists = false;
            try (PreparedStatement ps = work.prepareStatement(
                    "SELECT EM_CODE,CA_CARDTYPE,CA_GUBUN,CO_COMPANYCODE FROM TB_CARD WHERE GROUP_CODE=? AND CA_CARDNO=?")) {
                ps.setString(1, c.groupCode);
                ps.setString(2, cardNo);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        exists = true; owner = rs.getString(1); oldState = rs.getString(2); oldGubun = rs.getString(3);
                        oldCompany = rs.getString(4);
                    }
                }
            }
            // 다른 사용자의 카드번호이면 나중에 들어온(M_UPDT가 늦은) 사용자가 가져간다.
            boolean takeover = exists && owner != null && !owner.trim().equals(key);
            if (takeover && ownedByLater(owner.trim(), cardNo, r)) return Outcome.UNCHANGED;

            boolean change = false;
            if (takeover) {
                // 이전 소유자의 권한을 모두 회수한다. 새 소유자의 권한은 아래 카드 교체에서 새 소유자의 기존 카드로부터 받는다.
                int revoked = revokePermissions(cardNo, now);
                try (PreparedStatement ps = work.prepareStatement(
                        "UPDATE TB_CARD SET EM_CODE=?,CA_GUBUN=?,CA_CARDTYPE=?,CO_COMPANYCODE=?,CA_UPDATETIME=?,CA_UPDATEOPERATOR=? "
                                + "WHERE GROUP_CODE=? AND CA_CARDNO=?")) {
                    ps.setString(1, key); ps.setString(2, gubun); ps.setString(3, state); ps.setString(4, company);
                    ps.setString(5, now); ps.setString(6, OPERATOR); ps.setString(7, c.groupCode); ps.setString(8, cardNo);
                    ps.executeUpdate();
                }
                cur.add(new Change(owner.trim(), "CARD", "UPDATE", "카드 회수: CA_CARDNO=" + cardNo + " → 사용자 " + key
                        + "; 권한 회수 " + revoked + "건"));
                cur.add(new Change(key, "CARD", "UPDATE", "카드 소유자 변경: CA_CARDNO=" + cardNo + "; EM_CODE " + owner.trim() + " → " + key
                        + "; CA_GUBUN=" + gubun + "; CA_CARDTYPE=" + state));
                change = true;
            } else if (!exists) {
                try (PreparedStatement ps = work.prepareStatement(
                        "INSERT INTO TB_CARD (GROUP_CODE,CA_CARDNO,CA_GUBUN,CA_CARDTYPE,CO_COMPANYCODE,EM_CODE,CA_UPDATETIME,CA_UPDATEOPERATOR) "
                                + "VALUES (?,?,?,?,?,?,?,?)")) {
                    ps.setString(1, c.groupCode); ps.setString(2, cardNo); ps.setString(3, gubun); ps.setString(4, state);
                    ps.setString(5, company); ps.setString(6, key); ps.setString(7, now); ps.setString(8, OPERATOR);
                    ps.executeUpdate();
                }
                cur.add(new Change(key, "CARD", "INSERT", "신규 카드: CA_CARDNO=" + cardNo + "; CA_GUBUN=" + gubun + "; CA_CARDTYPE=" + state));
                change = true;
            } else if (!state.equals(Values.nvl(oldState, "")) || !gubun.equals(Values.nvl(oldGubun, ""))
                    || !Values.nvl(company, "").equals(Values.nvl(oldCompany, ""))) {
                try (PreparedStatement ps = work.prepareStatement(
                        "UPDATE TB_CARD SET CA_GUBUN=?,CA_CARDTYPE=?,CO_COMPANYCODE=?,CA_UPDATETIME=?,CA_UPDATEOPERATOR=? "
                                + "WHERE GROUP_CODE=? AND CA_CARDNO=?")) {
                    ps.setString(1, gubun); ps.setString(2, state); ps.setString(3, company);
                    ps.setString(4, now); ps.setString(5, OPERATOR); ps.setString(6, c.groupCode); ps.setString(7, cardNo);
                    ps.executeUpdate();
                }
                // 카드 상태가 바뀌면 컨트롤러가 다시 받도록 재전송 대기. 권한(DE_PERMIT)은 건드리지 않는다.
                StringBuilder d = new StringBuilder("CA_CARDNO=" + cardNo);
                if (!state.equals(Values.nvl(oldState, ""))) d.append("; CA_CARDTYPE(카드상태) ").append(oldState == null ? "(없음)" : oldState.trim()).append(" → ").append(state);
                if (!gubun.equals(Values.nvl(oldGubun, ""))) d.append("; CA_GUBUN(인증수단) ").append(oldGubun == null ? "(없음)" : oldGubun.trim()).append(" → ").append(gubun);
                if (!Values.nvl(company, "").equals(Values.nvl(oldCompany, ""))) d.append("; CO_COMPANYCODE ").append(oldCompany == null ? "(없음)" : oldCompany.trim()).append(" → ").append(company);
                if (!state.equals(Values.nvl(oldState, ""))) {
                    int n = resend(cardNo, now);
                    d.append("; 권한 재전송 대기(DE_RCVACK=N) ").append(n).append("건");
                }
                cur.add(new Change(key, "CARD", "UPDATE", d.toString()));
                change = true;
            }

            // 1인 1카드(카드 교체): 새 카드가 정상이든 정지·분실이든, 구카드가 어떤 상태이든 동일하게 처리한다.
            // 구카드 권한(L)을 신카드로 복사(RCVACK='N') → 구카드 권한 DE_PERMIT='N',RCVACK='N'
            // (컨트롤러에서 삭제되도록 남겨 둠) → TB_CARD에서 구카드 삭제.
            List<String> others = new ArrayList<>();
            try (PreparedStatement ps = work.prepareStatement(
                    "SELECT CA_CARDNO FROM TB_CARD WHERE GROUP_CODE=? AND EM_CODE=? AND CA_CARDNO<>?")) {   // 정지·분실 카드 포함
                ps.setString(1, c.groupCode); ps.setString(2, key); ps.setString(3, cardNo);
                try (ResultSet rs = ps.executeQuery()) { while (rs.next()) others.add(rs.getString(1).trim()); }
            }
            for (String o : others) {
                int copied = copyPermissions(o, cardNo, now);
                int revoked = revokePermissions(o, now);
                try (PreparedStatement ps = work.prepareStatement("DELETE FROM TB_CARD WHERE GROUP_CODE=? AND CA_CARDNO=?")) {
                    ps.setString(1, c.groupCode); ps.setString(2, o);
                    ps.executeUpdate();
                }
                cur.add(new Change(key, "CARD", "REPLACE", "카드 교체: 구카드 " + o + " 삭제 → 신카드 " + cardNo
                        + "; 권한 복사 " + copied + "건, 구카드 권한 회수 " + revoked + "건"));
                change = true;
            }
            return change ? Outcome.CHANGED : Outcome.UNCHANGED;
        }

        /**
         * 현재 소유자의 소스 카드도 같은 번호이고 더 나중에 바뀐 것이면 true(이번 행은 반영하지 않는다).
         * 전체실행·보류 재처리로 이전 사용자의 행을 다시 읽어도 소유자가 되돌아가지 않게 한다.
         * M_UPDT가 같으면 읽는 순서(M_UPDT, M_KEY)상 뒤인 쪽이 가진다.
         */
        boolean ownedByLater(String owner, String cardNo, CardRow r) throws SQLException {
            try (PreparedStatement ps = src.prepareStatement(
                    "SELECT M_KEY,M_CARDTYPE,M_AUTHTYPE,M_CARDCNT,M_CARDNO,M_CARDSTOP,M_UPDT FROM " + c.cardTable + " WHERE M_KEY=?")) {
                ps.setString(1, owner);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        CardRow o = new CardRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                                rs.getString(5), rs.getString(6), rs.getString(7));
                        if (CardRules.validate(o) != null || !cardNo.equals(CardRules.cardNo(o).no())) continue;
                        int cmp = Values.nvl(o.updt(), "").compareTo(Values.nvl(r.updt(), ""));
                        if (cmp > 0 || (cmp == 0 && owner.compareTo(r.key().trim()) > 0)) return true;
                    }
                }
            }
            return false;
        }

        /**
         * Y_MCARDTYPE.M_KEY와 같은 키의 Y_MEMBER를 소스에서 읽어 변경이 있으면 TB_EMPLOYEE 등에 반영한다.
         * 소스에 없거나 중복이거나 검증 실패면 구성원 갱신만 건너뛰고 카드 처리는 계속한다.
         */
        /** @return 퇴직자라서 처리하지 않는 구성원이면 true */
        boolean syncMember(String key) throws SQLException {
            MemberRow row = null;
            try (PreparedStatement ps = src.prepareStatement(
                    "SELECT " + MemberApplier.columns(c.memberKeyColumn) + " FROM " + c.memberTable + " WHERE " + c.memberKeyColumn + "=?")) {
                ps.setString(1, key);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        row = MemberApplier.read(rs);
                        if (rs.next()) {
                            problems.add(new Problem(key, "DUP_KEY", "소스에 같은 학번/교번이 2건 이상 존재하여 구성원 갱신을 건너뜀: " + key));
                            return false;
                        }
                    }
                }
            }
            if (row == null) return false;
            String campus = c.campus == null ? "" : c.campus.trim();
            if (!campus.isEmpty() && !campus.equals(Values.nvl(row.campus(), "").trim())) return true;   // 연동 대상이 아닌 캠퍼스: 카드도 처리하지 않음
            if (applier == null) applier = new MemberApplier(c, work, DB_CS);
            MemberApplier.Result res = applier.apply(row);
            cur.addAll(applier.changes);
            switch (res) {
                case INSERTED, UPDATED -> members++;
                case INVALID -> problems.add(new Problem(key, applier.problem.code(), applier.problem.message()));
                case UNCHANGED, EXPIRED, SKIPPED -> { }
            }
            for (MemberApplier.Issue w : applier.warnings) problems.add(new Problem(key, w.code(), w.message()));
            return res == MemberApplier.Result.SKIPPED || res == MemberApplier.Result.EXPIRED;
        }

        /** 카드 상태 변경 시 해당 카드의 권한 행을 재전송 대기(DE_RCVACK='N')로 둔다. DE_PERMIT은 그대로 둔다. */
        int resend(String cardNo, String now) throws SQLException {
            try (PreparedStatement ps = work.prepareStatement(
                    "UPDATE TB_DEVICECARDNO SET DE_RCVACK='N',DE_UPDATETIME=?,DE_UPDATEOPERATOR=? "
                            + "WHERE GROUP_CODE=? AND CA_CARDNO=?")) {
                ps.setString(1, now); ps.setString(2, OPERATOR); ps.setString(3, c.groupCode); ps.setString(4, cardNo);
                return ps.executeUpdate();
            }
        }

        /** 교체되는 구카드의 권한 행을 삭제 상태(DE_PERMIT='N')로 바꾸고 재전송 대기(DE_RCVACK='N')로 둔다. */
        int revokePermissions(String cardNo, String now) throws SQLException {
            try (PreparedStatement ps = work.prepareStatement(
                    "UPDATE TB_DEVICECARDNO SET DE_PERMIT='N',DE_RCVACK='N',DE_UPDATETIME=?,DE_UPDATEOPERATOR=? "
                            + "WHERE GROUP_CODE=? AND CA_CARDNO=?")) {
                ps.setString(1, now); ps.setString(2, OPERATOR); ps.setString(3, c.groupCode); ps.setString(4, cardNo);
                return ps.executeUpdate();
            }
        }

        /** 구카드의 권한(L)을 신카드로 복사한다. 신카드에 같은 장치의 권한 행(회수된 N 등)이 있으면 구카드 값으로 덮어쓴다. */
        int copyPermissions(String from, String to, String now) throws SQLException {
            int updated;
            try (PreparedStatement ps = work.prepareStatement(
                    "UPDATE t SET t.DE_DOOR1=s.DE_DOOR1,t.DE_DOOR2=s.DE_DOOR2,t.DE_USEACCESS=s.DE_USEACCESS,t.DE_USEALARM=s.DE_USEALARM,"
                            + "t.DE_TIMECODE=s.DE_TIMECODE,t.DE_PERMIT=s.DE_PERMIT,t.DE_RCVACK='N',t.DE_UPDATETIME=?,t.DE_UPDATEOPERATOR=?,"
                            + "t.AC_MCUID=s.AC_MCUID FROM TB_DEVICECARDNO t JOIN TB_DEVICECARDNO s ON s.GROUP_CODE=t.GROUP_CODE "
                            + "AND s.AC_NODENO=t.AC_NODENO AND s.AC_ECUID=t.AC_ECUID "
                            + "WHERE t.GROUP_CODE=? AND t.CA_CARDNO=? AND s.CA_CARDNO=? AND s.DE_PERMIT='L'")) {
                ps.setString(1, now); ps.setString(2, OPERATOR);
                ps.setString(3, c.groupCode); ps.setString(4, to); ps.setString(5, from);
                updated = ps.executeUpdate();
            }
            try (PreparedStatement ps = work.prepareStatement(
                    "INSERT INTO TB_DEVICECARDNO (GROUP_CODE,AC_NODENO,AC_ECUID,CA_CARDNO,DE_DOOR1,DE_DOOR2,DE_USEACCESS,DE_USEALARM,"
                            + "DE_TIMECODE,DE_PERMIT,DE_RCVACK,DE_UPDATETIME,DE_UPDATEOPERATOR,AC_MCUID) "
                            + "SELECT s.GROUP_CODE,s.AC_NODENO,s.AC_ECUID,?,s.DE_DOOR1,s.DE_DOOR2,s.DE_USEACCESS,s.DE_USEALARM,"
                            + "s.DE_TIMECODE,s.DE_PERMIT,'N',?,?,s.AC_MCUID FROM TB_DEVICECARDNO s "
                            + "WHERE s.GROUP_CODE=? AND s.CA_CARDNO=? AND s.DE_PERMIT='L' AND NOT EXISTS "
                            + "(SELECT 1 FROM TB_DEVICECARDNO t WHERE t.GROUP_CODE=s.GROUP_CODE AND t.AC_NODENO=s.AC_NODENO "
                            + "AND t.AC_ECUID=s.AC_ECUID AND t.CA_CARDNO=?)")) {
                ps.setString(1, to); ps.setString(2, now); ps.setString(3, OPERATOR);
                ps.setString(4, c.groupCode); ps.setString(5, from); ps.setString(6, to);
                return updated + ps.executeUpdate();
            }
        }

        /** 같은 사용자의 이전 보류는 최신 상태로 대체한다. */
        void addPending(CardRow r, String key) throws SQLException {
            try (PreparedStatement d = work.prepareStatement("DELETE FROM YS_PENDING WHERE SOURCE='CARD' AND EM_CODE=?")) {
                d.setString(1, key);
                d.executeUpdate();
            }
            try (PreparedStatement ps = work.prepareStatement(
                    "INSERT INTO YS_PENDING (EM_CODE,SOURCE,PAYLOAD,REASON) VALUES (?,'CARD',?,'NO_MEMBER')")) {
                ps.setString(1, key);
                ps.setString(2, r.toPayload());
                ps.executeUpdate();
            }
        }

        // ---- 상태·로그

        String readState() throws SQLException {
            try (PreparedStatement ps = logCon.prepareStatement("SELECT LAST_KEY FROM YS_JOB_STATE WHERE JOB_NAME=?")) {
                ps.setString(1, kind().name());
                try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Values.trimToNull(rs.getString(1)) : null; }
            }
        }

        void writeState(String key) throws SQLException {
            try (PreparedStatement up = logCon.prepareStatement(
                    "UPDATE YS_JOB_STATE SET LAST_KEY=?,LAST_RUN=GETDATE(),LAST_OK=?,UPDATED_AT=GETDATE() WHERE JOB_NAME=?")) {
                up.setString(1, key); up.setBoolean(2, errors == 0); up.setString(3, kind().name());
                if (up.executeUpdate() == 0) {
                    try (PreparedStatement in = logCon.prepareStatement(
                            "INSERT INTO YS_JOB_STATE (JOB_NAME,LAST_KEY,LAST_RUN,LAST_OK) VALUES (?,?,GETDATE(),?)")) {
                        in.setString(1, kind().name()); in.setString(2, key); in.setBoolean(3, errors == 0);
                        in.executeUpdate();
                    }
                }
            }
        }

        void writeLog(JobResult r) {
            try {
                long logId;
                try (PreparedStatement ps = logCon.prepareStatement(
                        "INSERT INTO YS_SYNC_LOG (JOB_NAME,STARTED_AT,FINISHED_AT,READ_CNT,OK_CNT,ERR_CNT,SKIP_CNT,DRY_RUN,MESSAGE) "
                                + "VALUES (?,?,GETDATE(),?,?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, kind().name());
                    ps.setTimestamp(2, Timestamp.valueOf(start));
                    ps.setInt(3, r.read()); ps.setInt(4, r.ok()); ps.setInt(5, r.error()); ps.setInt(6, r.skipped());
                    ps.setBoolean(7, c.dryRun);
                    ps.setString(8, cut(r.message(), 500));
                    ps.executeUpdate();
                    try (ResultSet rs = ps.getGeneratedKeys()) { rs.next(); logId = rs.getLong(1); }
                }
                ChangeLog.write(logCon, logId, changes, c.dryRun);
                for (Problem p : problems) {
                    log.warn("연동 오류 {} {}: {}", p.key() == null ? "" : p.key().trim(), p.code(), p.msg());
                    try (PreparedStatement ps = logCon.prepareStatement(
                            "INSERT INTO YS_SYNC_ERROR (LOG_ID,SRC_KEY,ERR_CODE,MESSAGE) VALUES (?,?,?,?)")) {
                        ps.setLong(1, logId);
                        ps.setString(2, cut(p.key() == null ? null : p.key().trim(), 40));
                        ps.setString(3, p.code());
                        ps.setString(4, cut(p.msg(), 500));
                        ps.executeUpdate();
                    }
                }
            } catch (SQLException e) {
                log.warn("YS_SYNC_LOG 기록 실패", e);
            }
        }
    }
}
