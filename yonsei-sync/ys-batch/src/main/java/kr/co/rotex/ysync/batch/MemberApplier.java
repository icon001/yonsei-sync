package kr.co.rotex.ysync.batch;

import kr.co.rotex.ysync.core.MemberRow;
import kr.co.rotex.ysync.core.MemberRules;
import kr.co.rotex.ysync.core.Values;
import kr.co.rotex.ysync.infra.AppConfig;

import java.nio.charset.Charset;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Y_MEMBER 1건을 TB_COMPANY/TB_POSI/TB_EMPLOYEE에 반영한다(일배치와 카드 실시간이 함께 사용).
 * CO_COMPANYCODE는 설정값(기본 '001') 고정, 지점코드=Y_LEVEL1, 부서코드=Y_LEVEL2.
 * 호출자가 트랜잭션·세이브포인트를 관리한다. 롤백했다면 {@link #clearCache()}를 불러야 한다.
 */
final class MemberApplier implements AutoCloseable {
    enum Result { INSERTED, UPDATED, UNCHANGED, INVALID, EXPIRED, SKIPPED }

    record Issue(String code, String message) { }

    /** 매핑 규칙이 바뀌면 값을 올려, 이미 반영된 구성원도 한 번 다시 반영시킨다. */
    private static final String RULE_VERSION = "org5";
    private static final String OPERATOR = "YSYNC";
    private static final DateTimeFormatter TS14 = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final AppConfig c;
    private final Connection work;
    private final Charset cs;
    private final OrgCodeMap org;
    private final PreparedStatement selHash, updHash, insHash, updEmp, updEmpKeepRetire, selEmp, insEmp;
    private final int nameMax;
    /** 재직(퇴직 아님)을 뜻하는 퇴직일 값. */
    static final String NO_RETIRE = "99991231";
    private final String today = LocalDateTime.now().format(TS14).substring(0, 8);

    /** 마지막 apply의 결과 부가정보. */
    Issue problem;
    final List<Issue> warnings = new ArrayList<>();

    MemberApplier(AppConfig c, Connection work, Charset cs) throws SQLException {
        this.c = c;
        this.work = work;
        this.cs = cs;
        this.nameMax = columnBytes(work, "TB_EMPLOYEE", "EM_NAME", MemberRules.EM_NAME_MAX_BYTES);
        this.org = new OrgCodeMap(work, c.groupCode, c.companyCode, c.companyName, cs);
        selHash = work.prepareStatement("SELECT ROW_HASH FROM YS_MEMBER_HASH WHERE EM_CODE=?");
        updHash = work.prepareStatement("UPDATE YS_MEMBER_HASH SET ROW_HASH=?,UPDATED_AT=GETDATE() WHERE EM_CODE=?");
        insHash = work.prepareStatement("INSERT INTO YS_MEMBER_HASH (EM_CODE,ROW_HASH) VALUES (?,?)");
        updEmp = work.prepareStatement(
                "UPDATE TB_EMPLOYEE SET CO_COMPANYCODE=?,CO_JIJUMCODE=?,CO_DEPARTCODE=?,PO_POSICODE=?,EM_NAME=?,"
                        + "EM_RETIREDATE=?,WG_CODE=?,EM_UPDATETIME=?,EM_UPDATEOPERATOR=? WHERE GROUP_CODE=? AND EM_CODE=?");
        // EM_RETIREDATE를 SET에 넣지 않는 변형: 기존 ZTBMS 트리거(trg_TB_EMPLOYEEEXPIRECHANGE_Update)는 UPDATE(EM_RETIREDATE)일 때만 동작한다.
        updEmpKeepRetire = work.prepareStatement(
                "UPDATE TB_EMPLOYEE SET CO_COMPANYCODE=?,CO_JIJUMCODE=?,CO_DEPARTCODE=?,PO_POSICODE=?,EM_NAME=?,"
                        + "WG_CODE=?,EM_UPDATETIME=?,EM_UPDATEOPERATOR=? WHERE GROUP_CODE=? AND EM_CODE=?");
        selEmp = work.prepareStatement("SELECT EM_RETIREDATE,CO_COMPANYCODE,CO_JIJUMCODE,CO_DEPARTCODE,PO_POSICODE,EM_NAME,WG_CODE "
                + "FROM TB_EMPLOYEE WHERE GROUP_CODE=? AND EM_CODE=?");
        insEmp = work.prepareStatement(
                "INSERT INTO TB_EMPLOYEE (GROUP_CODE,EM_CODE,CO_COMPANYCODE,CO_JIJUMCODE,CO_DEPARTCODE,PO_POSICODE,"
                        + "EM_NAME,EM_RETIREDATE,WG_CODE,EM_UPDATETIME,EM_UPDATEOPERATOR) VALUES (?,?,?,?,?,?,?,?,?,?,?)");
    }

    /** 실제 컬럼 길이(바이트)를 읽는다. 읽지 못하거나 무제한(-1)이면 기본값/큰 값을 쓴다. */
    private static int columnBytes(Connection con, String table, String column, int dflt) {
        try (PreparedStatement ps = con.prepareStatement(
                "SELECT CHARACTER_MAXIMUM_LENGTH FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME=? AND COLUMN_NAME=?")) {
            ps.setString(1, table);
            ps.setString(2, column);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    int n = rs.getInt(1);
                    if (rs.wasNull()) return dflt;
                    return n < 0 ? Integer.MAX_VALUE : n;
                }
            }
        } catch (SQLException ignore) { }
        return dflt;
    }

    /** 구성원 조회 컬럼(일배치·실시간 공통). 순서는 {@link #read}와 같아야 한다. */
    static String columns(String keyColumn) {
        return "Y_CAMPUS,Y_LEVEL1,Y_LEVEL1_NAME,Y_LEVEL2,Y_LEVEL2_NAME,Y_GUBUN,Y_GUBUN_NAME,Y_NAME," + keyColumn + ",Y_STATUS,Y_UPDT";
    }

    static MemberRow read(ResultSet rs) throws SQLException {
        return new MemberRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9),
                rs.getObject(10) == null ? null : rs.getInt(10), rs.getString(11));
    }

    void clearCache() { org.clearCache(); }

    /** 이번 apply()에서 일어난 변경 내용(필드별 이전→이후). apply()마다 비운다. */
    final java.util.List<Change> changes = new java.util.ArrayList<>();

    /** selEmp 조회 순서와 같은 변경 필드 표시 이름. */
    private static final String[] FIELDS = {"EM_RETIREDATE(퇴직일)", "CO_COMPANYCODE(회사)", "CO_JIJUMCODE(지점)", "CO_DEPARTCODE(부서)",
            "PO_POSICODE(직급)", "EM_NAME(이름)", "WG_CODE(근무구분)"};

    @Override
    public void close() {
        for (PreparedStatement ps : new PreparedStatement[]{selHash, updHash, insHash, updEmp, updEmpKeepRetire, selEmp, insEmp}) {
            try { ps.close(); } catch (SQLException ignore) { }
        }
    }

    Result apply(MemberRow r) throws SQLException {
        problem = null;
        warnings.clear();
        changes.clear();
        MemberRules.Problem p = MemberRules.validate(r);
        if (p != null) { problem = new Issue(p.code(), p.message()); return Result.INVALID; }

        String key = r.key().trim();
        // 퇴직자(졸업·제적·수료)는 우리 쪽 사원정보에 없으면 처리하지 않는다. 이미 있으면 퇴직으로 갱신한다.
        if (MemberRules.isRetired(r) && !employeeExists(key)) return Result.SKIPPED;
        String wg = MemberRules.wgCode(r);
        String hash = MemberRules.hash(r, RULE_VERSION + "|" + c.companyCode);
        selHash.setString(1, key);
        String oldHash = null;
        try (ResultSet h = selHash.executeQuery()) { if (h.next()) oldHash = h.getString(1); }
        if (hash.equals(oldHash)) return Result.UNCHANGED;

        // 지점코드 = Y_LEVEL1, 부서코드 = Y_LEVEL2 (소스 코드를 3자리 ZTBMS 코드로 매핑)
        String jijum = Values.blank(r.level1()) ? org.noLevel1()   // 상위부서가 비면 지점코드 '000'(회사 직속)
                : org.level1(Values.nvl(r.campus(), "").trim() + "|" + r.level1().trim(), r.level1Name());
        String depart = Values.blank(r.level2()) ? OrgCodeMap.NONE : org.level2(jijum, r.level2().trim(), r.level2Name());
        String posi = MemberRules.posiCode(r.gubun());
        org.ensurePosi(posi, r.gubunName());

        String name = r.name().trim();
        String nameCut = MemberRules.truncateBytes(name, nameMax, cs);
        if (!nameCut.equals(name))
            warnings.add(new Issue("W_NAME_TRUNC", "이름이 " + nameMax + "바이트 초과하여 절단: " + name));
        String now = LocalDateTime.now().format(TS14);

        // 0건 UPDATE도 기존 트리거를 발동시켜(deleted가 비어 CO_COMPANYCODE=NULL) 실패하므로, 존재 여부를 먼저 확인한다.
        boolean exists;
        String oldRetire = null;
        String[] old = new String[7];
        selEmp.setString(1, c.groupCode);
        selEmp.setString(2, key);
        try (ResultSet e = selEmp.executeQuery()) {
            exists = e.next();
            if (exists) {
                oldRetire = Values.trimToNull(e.getString(1));
                for (int k = 0; k < 7; k++) old[k] = Values.trimToNull(e.getString(k + 1));
            }
        }
        // 퇴직일은 원본 Y_UPDT가 아니라 "퇴직 상태로 바뀐 것을 처음 연동한 날"이다. 이미 퇴직일이 있으면 그대로 둔다(보관기간 기준).
        // 다시 재직 상태가 되면 퇴직일을 99991231(만료 없음)로 바꾼다. 퇴직일이 원래 없던 재직자는 비워 둔다.
        String retire = MemberRules.isRetired(r)
                ? (oldRetire != null && !NO_RETIRE.equals(oldRetire) ? oldRetire : today)
                : (oldRetire != null ? NO_RETIRE : null);
        Result res;
        if (exists) {
            // 퇴직일이 바뀔 때만 EM_RETIREDATE를 갱신한다(바뀌지 않으면 만료변경 트리거를 건드리지 않는다).
            boolean sameRetire = java.util.Objects.equals(oldRetire, Values.trimToNull(retire));
            PreparedStatement u = sameRetire ? updEmpKeepRetire : updEmp;
            int i = 1;
            u.setString(i++, c.companyCode);
            u.setString(i++, jijum);
            u.setString(i++, depart);
            u.setString(i++, posi);
            u.setString(i++, nameCut);
            if (!sameRetire) setNullable(u, i++, retire);
            u.setString(i++, wg);
            u.setString(i++, now);
            u.setString(i++, OPERATOR);
            u.setString(i++, c.groupCode);
            u.setString(i, key);
            u.executeUpdate();
            res = Result.UPDATED;
            String[] nu = {retire, c.companyCode, jijum, depart, posi, nameCut, wg};
            StringBuilder d = new StringBuilder();
            for (int k = 0; k < 7; k++) {
                String o = old[k], n = Values.trimToNull(nu[k]);
                if (java.util.Objects.equals(o, n)) continue;
                if (d.length() > 0) d.append("; ");
                d.append(FIELDS[k]).append(' ').append(o == null ? "(없음)" : o).append(" → ").append(n == null ? "(없음)" : n);
            }
            // Y_STATUS(근무구분)가 바뀌면 그 사원의 카드를 컨트롤러로 다시 보낸다. 근무구분이 비어 있던 사원을 처음 채우는 것은 변경으로 보지 않는다.
            if (old[6] != null && !old[6].equals(wg)) {
                int n = resendCards(key, now);
                if (n > 0) d.append("; 권한 재전송 대기(DE_RCVACK=N) ").append(n).append("건");
            }
            changes.add(new Change(key, "EMPLOYEE", "UPDATE", d.length() > 0 ? d.toString() : "변경 필드 없음(원본 부서명/규칙 갱신)"));
        } else {
            insEmp.setString(1, c.groupCode);
            insEmp.setString(2, key);
            insEmp.setString(3, c.companyCode);
            insEmp.setString(4, jijum);
            insEmp.setString(5, depart);
            insEmp.setString(6, posi);
            insEmp.setString(7, nameCut);
            setNullable(insEmp, 8, retire);
            insEmp.setString(9, wg);
            insEmp.setString(10, now);
            insEmp.setString(11, OPERATOR);
            insEmp.executeUpdate();
            res = Result.INSERTED;
            changes.add(new Change(key, "EMPLOYEE", "INSERT", "신규 등록: 이름=" + nameCut + "; CO_JIJUMCODE=" + jijum + "; CO_DEPARTCODE=" + depart
                    + "; PO_POSICODE=" + posi + "; WG_CODE=" + wg + (retire == null ? "" : "; EM_RETIREDATE=" + retire)));
        }
        // 퇴직·휴직은 WG_CODE를 바꾸고 권한을 재전송할 뿐이다. 카드 상태(CA_CARDTYPE)는 Y_MCARDTYPE.M_CARDSTOP으로만 결정한다.
        if (oldHash == null) { insHash.setString(1, key); insHash.setString(2, hash); insHash.executeUpdate(); }
        else { updHash.setString(1, hash); updHash.setString(2, key); updHash.executeUpdate(); }
        return res;
    }

    /** 사원이 가진 모든 카드의 권한 행을 재전송 대기(DE_RCVACK='N')로 둔다. DE_PERMIT은 그대로 둔다. */
    private int resendCards(String key, String now) throws SQLException {
        try (PreparedStatement ps = work.prepareStatement(
                "UPDATE TB_DEVICECARDNO SET DE_RCVACK='N',DE_UPDATETIME=?,DE_UPDATEOPERATOR=? "
                        + "WHERE GROUP_CODE=? AND CA_CARDNO IN (SELECT CA_CARDNO FROM TB_CARD WHERE GROUP_CODE=? AND EM_CODE=?)")) {
            ps.setString(1, now);
            ps.setString(2, OPERATOR);
            ps.setString(3, c.groupCode);
            ps.setString(4, c.groupCode);
            ps.setString(5, key);
            return ps.executeUpdate();
        }
    }

    private boolean employeeExists(String key) throws SQLException {
        selEmp.setString(1, c.groupCode);
        selEmp.setString(2, key);
        try (ResultSet e = selEmp.executeQuery()) { return e.next(); }
    }

    /** 이 날짜(yyyyMMdd) 이하에 퇴직한 구성원이 삭제 대상. */
    static String expireBefore(AppConfig c, String todayYmd) {
        return java.time.LocalDate.parse(todayYmd, DateTimeFormatter.BASIC_ISO_DATE).minusMonths(c.retiredKeepMonths)
                .format(DateTimeFormatter.BASIC_ISO_DATE);
    }

    /**
     * 퇴직 보관기간이 지난 구성원 정리: 카드(TB_CARD)·사원(TB_EMPLOYEE)과 연동 보조 행은 지우고,
     * 카드권한(TB_DEVICECARDNO)은 지우지 않고 DE_PERMIT='N', DE_RCVACK='N'으로 바꿔 컨트롤러에서 삭제되게 한다. 이력·출입기록 테이블은 남긴다.
     */
    void purge(String key) throws SQLException {
        String now = LocalDateTime.now().format(TS14);
        String[] sql = {
                "UPDATE TB_DEVICECARDNO SET DE_PERMIT='N',DE_RCVACK='N',DE_UPDATETIME='" + now + "',DE_UPDATEOPERATOR='" + OPERATOR + "' "
                        + "WHERE GROUP_CODE=? AND CA_CARDNO IN (SELECT CA_CARDNO FROM TB_CARD WHERE GROUP_CODE=? AND EM_CODE=?)",
                "DELETE FROM TB_CARD WHERE GROUP_CODE=? AND EM_CODE=?",
                "DELETE FROM TB_EMPLOYEE WHERE GROUP_CODE=? AND EM_CODE=?",
                "DELETE FROM YS_MEMBER_HASH WHERE EM_CODE=?",
                "DELETE FROM YS_PENDING WHERE EM_CODE=?"};
        int[] nGroup = {2, 1, 1, 0, 0};
        for (int i = 0; i < sql.length; i++) {
            try (PreparedStatement ps = work.prepareStatement(sql[i])) {
                int n = 1;
                for (int g = 0; g < nGroup[i]; g++) ps.setString(n++, c.groupCode);
                ps.setString(n, key);
                ps.executeUpdate();
            }
        }
    }

    private static void setNullable(PreparedStatement ps, int i, String v) throws SQLException {
        if (v == null) ps.setNull(i, Types.VARCHAR); else ps.setString(i, v);
    }
}
