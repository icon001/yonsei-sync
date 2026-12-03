package kr.co.rotex.ysync.batch;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * 근무구분(TB_WORKGUBUN)을 Y_STATUS 기준으로 맞춘다. 프로그램을 처음 실행할 때(첫 작업 시작 시) 한 번만 하고,
 * 했다는 기록을 YS_JOB_STATE(JOB_NAME='WORKGUBUN_SETUP')에 남겨 이후에는 다시 맞추지 않는다.
 * WG_CODE 1~4는 Y_STATUS와 같고, 5는 학부생 수료, 6은 그 외 수료이다.
 * WG_TYPE(권한 전송 구분): 재학·휴학·학부생수료 = 1, 그 외 수료 = 2, 졸업·제적 = 3.
 */
final class WorkGubunSetup {
    private WorkGubunSetup() {}

    /** {WG_CODE, WG_TYPE, WG_NAME} */
    static final String[][] ROWS = {
            {"1", "1", "재학(재직)"},
            {"2", "1", "휴학(휴직)"},
            {"3", "3", "졸업"},
            {"4", "3", "제적"},
            {"5", "1", "수료(학부생)"},
            {"6", "2", "수료(그 외)"},
    };

    static final String STATE_NAME = "WORKGUBUN_SETUP";

    /** 기록이 없을 때만 {@link #ensure}를 하고 기록을 남긴다(같은 연결, 같은 트랜잭션). 맞춘 행 수를 돌려주며 이미 했으면 -1. */
    static int ensureOnce(Connection con, String groupCode) throws SQLException {
        try (PreparedStatement ps = con.prepareStatement("SELECT 1 FROM YS_JOB_STATE WHERE JOB_NAME=?")) {
            ps.setString(1, STATE_NAME);
            try (ResultSet rs = ps.executeQuery()) { if (rs.next()) return -1; }
        }
        int changed = ensure(con, groupCode);
        try (PreparedStatement ps = con.prepareStatement(
                "INSERT INTO YS_JOB_STATE (JOB_NAME,LAST_KEY,LAST_RUN,LAST_OK) VALUES (?,?,GETDATE(),1)")) {
            ps.setString(1, STATE_NAME);
            ps.setString(2, "DONE");
            ps.executeUpdate();
        }
        return changed;
    }

    /** 없는 행은 만들고 이름·구분이 다른 행은 고친다. 바꾼 행 수를 돌려준다. */
    static int ensure(Connection con, String groupCode) throws SQLException {
        int changed = 0;
        for (String[] r : ROWS) {
            int code = Integer.parseInt(r[0]);
            String curType = null, curName = null;
            boolean exists = false;
            try (PreparedStatement ps = con.prepareStatement(
                    "SELECT WG_TYPE, WG_NAME FROM TB_WORKGUBUN WHERE GROUP_CODE=? AND WG_CODE=?")) {
                ps.setString(1, groupCode);
                ps.setInt(2, code);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) { exists = true; curType = rs.getString(1); curName = rs.getString(2); }
                }
            }
            if (!exists) {
                try (PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO TB_WORKGUBUN (GROUP_CODE, WG_CODE, WG_TYPE, WG_NAME) VALUES (?,?,?,?)")) {
                    ps.setString(1, groupCode);
                    ps.setInt(2, code);
                    ps.setString(3, r[1]);
                    ps.setString(4, r[2]);
                    ps.executeUpdate();
                }
                changed++;
            } else if (!r[1].equals(curType == null ? null : curType.trim()) || !r[2].equals(curName == null ? null : curName.trim())) {
                try (PreparedStatement ps = con.prepareStatement(
                        "UPDATE TB_WORKGUBUN SET WG_TYPE=?, WG_NAME=? WHERE GROUP_CODE=? AND WG_CODE=?")) {
                    ps.setString(1, r[1]);
                    ps.setString(2, r[2]);
                    ps.setString(3, groupCode);
                    ps.setInt(4, code);
                    ps.executeUpdate();
                }
                changed++;
            }
        }
        return changed;
    }
}
