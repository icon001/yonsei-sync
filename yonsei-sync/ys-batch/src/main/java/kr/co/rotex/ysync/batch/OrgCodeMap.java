package kr.co.rotex.ysync.batch;

import kr.co.rotex.ysync.core.MemberRules;

import java.nio.charset.Charset;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.HashMap;
import java.util.Map;

/**
 * 학교 조직 코드 → ZTBMS 3자리 코드 매핑(YS_CODEMAP)과 TB_COMPANY 자동 등록.
 * 최초 등장 시 001부터 순번 채번하고 이후 고정한다. 000은 "없음"으로 예약.
 * 트랜잭션이 롤백되면 캐시가 어긋나므로 호출자가 {@link #clearCache()}를 불러야 한다.
 */
final class OrgCodeMap {
    static final String NONE = "000";

    static final class OverflowException extends SQLException {
        OverflowException(String m) { super(m); }
    }

    private final Connection con;
    private final String group;
    private final String company;
    private final String companyName;
    private final Charset cs;
    private final Map<String, String> cache = new HashMap<>();

    OrgCodeMap(Connection con, String group, String company, String companyName, Charset dbCharset) {
        this.con = con;
        this.group = group;
        this.company = company;
        this.companyName = companyName;
        this.cs = dbCharset;
    }

    void clearCache() { cache.clear(); }

    /** 상위부서(Y_LEVEL1)가 비어 있을 때: 회사 직속(지점코드 '000')으로 두고 회사 행을 보장한다. */
    String noLevel1() throws SQLException {
        ensureCompany(NONE, NONE, companyName, "1");
        return NONE;
    }

    /** 지점코드(Y_LEVEL1): 회사(고정) 아래 지점 행(CO_JIJUMCODE=코드, CO_DEPARTCODE='000')을 보장한다. */
    String level1(String srcKey, String name) throws SQLException {
        String code = lookupOrAllocate("L1", "", srcKey);
        ensureCompany(NONE, NONE, companyName, "1");
        ensureCompany(code, NONE, name, "2");
        return code;
    }

    /** 부서코드(Y_LEVEL2): 지점 아래 부서 행(CO_JIJUMCODE=지점, CO_DEPARTCODE=코드)을 보장한다. */
    String level2(String level1Code, String srcKey, String name) throws SQLException {
        String code = lookupOrAllocate("L2", level1Code, srcKey);
        ensureCompany(level1Code, code, name, "3");   // 부서행: CO_GUBUN 3
        return code;
    }

    private String lookupOrAllocate(String kind, String parent, String srcKey) throws SQLException {
        String ck = kind + "|" + parent + "|" + srcKey;
        String hit = cache.get(ck);
        if (hit != null) return hit;
        String code = null;
        try (PreparedStatement ps = con.prepareStatement(
                "SELECT ZT_CODE FROM YS_CODEMAP WHERE KIND=? AND PARENT_CODE=? AND SRC_KEY=?")) {
            ps.setString(1, kind);
            ps.setString(2, parent);
            ps.setString(3, srcKey);
            try (ResultSet rs = ps.executeQuery()) { if (rs.next()) code = rs.getString(1).trim(); }
        }
        if (code == null) {
            int max = 0;
            try (PreparedStatement ps = con.prepareStatement(
                    "SELECT ISNULL(MAX(ZT_CODE),'000') FROM YS_CODEMAP WHERE KIND=? AND PARENT_CODE=?")) {
                ps.setString(1, kind);
                ps.setString(2, parent);
                try (ResultSet rs = ps.executeQuery()) { rs.next(); max = Integer.parseInt(rs.getString(1).trim()); }
            }
            if (max >= 999) throw new OverflowException(kind + " 코드 999 초과(3자리 한계), 부모=" + parent);
            code = String.format("%03d", max + 1);
            try (PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO YS_CODEMAP (KIND,PARENT_CODE,SRC_KEY,ZT_CODE) VALUES (?,?,?,?)")) {
                ps.setString(1, kind);
                ps.setString(2, parent);
                ps.setString(3, srcKey);
                ps.setString(4, code);
                ps.executeUpdate();
            }
        }
        cache.put(ck, code);
        return code;
    }

    /** TB_COMPANY 행(회사 고정, 지점·부서). 회사 행(000/000)은 없을 때만 만들고 이름은 덮어쓰지 않는다. */
    private void ensureCompany(String jijum, String depart, String rawName, String gubun) throws SQLException {
        String name = MemberRules.truncateBytes(rawName == null ? "" : rawName.trim(), MemberRules.CO_NAME_MAX_BYTES, cs);
        boolean root = NONE.equals(jijum) && NONE.equals(depart);
        String ck = "C|" + jijum + "|" + depart + "|" + name;
        if (cache.containsKey(ck)) return;
        String old = null, oldGubun = null;
        boolean exists = false;
        try (PreparedStatement ps = con.prepareStatement(
                "SELECT CO_NAME,CO_GUBUN FROM TB_COMPANY WHERE GROUP_CODE=? AND CO_COMPANYCODE=? AND CO_JIJUMCODE=? AND CO_DEPARTCODE=?")) {
            ps.setString(1, group);
            ps.setString(2, company);
            ps.setString(3, jijum);
            ps.setString(4, depart);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) { exists = true; old = rs.getString(1); oldGubun = rs.getString(2); }
            }
        }
        if (!exists) {
            try (PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO TB_COMPANY (GROUP_CODE,CO_COMPANYCODE,CO_JIJUMCODE,CO_DEPARTCODE,CO_NAME,CO_GUBUN) VALUES (?,?,?,?,?,?)")) {
                ps.setString(1, group);
                ps.setString(2, company);
                ps.setString(3, jijum);
                ps.setString(4, depart);
                ps.setString(5, name);
                ps.setString(6, gubun);
                ps.executeUpdate();
            }
        } else if (!gubun.equals(oldGubun == null ? "" : oldGubun.trim())) {
            // 구분이 규칙(1 회사, 2 지점, 3 부서)과 다르면 바로잡는다(이름은 회사 행이 아닐 때만 갱신).
            try (PreparedStatement ps = con.prepareStatement(
                    "UPDATE TB_COMPANY SET CO_GUBUN=?" + (root ? "" : ",CO_NAME=?") + " WHERE GROUP_CODE=? AND CO_COMPANYCODE=? AND CO_JIJUMCODE=? AND CO_DEPARTCODE=?")) {
                int i = 1;
                ps.setString(i++, gubun);
                if (!root) ps.setString(i++, name);
                ps.setString(i++, group); ps.setString(i++, company); ps.setString(i++, jijum); ps.setString(i, depart);
                ps.executeUpdate();
            }
        } else if (!root && (old == null || !old.trim().equals(name))) {
            try (PreparedStatement ps = con.prepareStatement(
                    "UPDATE TB_COMPANY SET CO_NAME=? WHERE GROUP_CODE=? AND CO_COMPANYCODE=? AND CO_JIJUMCODE=? AND CO_DEPARTCODE=?")) {
                ps.setString(1, name);
                ps.setString(2, group);
                ps.setString(3, company);
                ps.setString(4, jijum);
                ps.setString(5, depart);
                ps.executeUpdate();
            }
        }
        cache.put(ck, "1");
    }

    /** 직위(구분) 행을 없으면 만든다. TB_POSI의 키는 (그룹, 회사코드, 직위코드). */
    void ensurePosi(String posi, String rawName) throws SQLException {
        String ck = "P|" + company + "|" + posi;
        if (cache.containsKey(ck)) return;
        boolean exists;
        try (PreparedStatement ps = con.prepareStatement(
                "SELECT 1 FROM TB_POSI WHERE GROUP_CODE=? AND CO_COMPANYCODE=? AND PO_POSICODE=?")) {
            ps.setString(1, group);
            ps.setString(2, company);
            ps.setString(3, posi);
            try (ResultSet rs = ps.executeQuery()) { exists = rs.next(); }
        }
        if (!exists) {
            try (PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO TB_POSI (GROUP_CODE,CO_COMPANYCODE,PO_POSICODE,PO_NAME) VALUES (?,?,?,?)")) {
                ps.setString(1, group);
                ps.setString(2, company);
                ps.setString(3, posi);
                String n = MemberRules.truncateBytes(rawName == null ? "" : rawName.trim(), 30, cs);
                if (n.isEmpty()) ps.setNull(4, Types.VARCHAR); else ps.setString(4, n);
                ps.executeUpdate();
            }
        }
        cache.put(ck, "1");
    }
}
