package kr.co.rotex.ysync.core;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;

/** Y_MEMBER 변환 규칙(DB 비의존). PRD §5.1, §6.2. */
public final class MemberRules {
    public static final int EM_CODE_MAX = 20;
    public static final int EM_NAME_MAX_BYTES = 20;
    public static final int CO_NAME_MAX_BYTES = 30;

    private MemberRules() {}

    /** 검증 실패 사유. code는 YS_SYNC_ERROR.ERR_CODE에 저장된다. */
    public record Problem(String code, String message) {}

    /** 대상 DB 코드페이지 기준 바이트 수가 max를 넘지 않도록 글자 단위로 자른다. */
    public static String truncateBytes(String s, int max, Charset cs) {
        if (s == null) return null;
        int bytes = 0;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            int n = ch.getBytes(cs).length;
            if (bytes + n > max) break;
            bytes += n;
            sb.append(ch);
            i += Character.charCount(cp);
        }
        return sb.toString();
    }

    public static int byteLength(String s, Charset cs) { return s == null ? 0 : s.getBytes(cs).length; }

    /** 반환 null이면 정상. */
    public static Problem validate(MemberRow r) {
        String key = Values.trimToNull(r.key());
        if (key == null) return new Problem("KEY_MISSING", "학번/교번이 비어 있음");
        if (key.length() > EM_CODE_MAX) return new Problem("KEY_TOO_LONG", "학번/교번이 " + EM_CODE_MAX + "자 초과: " + key);
        if (Values.blank(r.name())) return new Problem("NAME_MISSING", "이름이 비어 있음");
        // 상위부서(Y_LEVEL1)가 비어 있어도 오류가 아니다: 지점코드는 '000'(회사 직속)으로 처리한다.
        String g = Values.trimToNull(r.gubun());
        if (g == null || g.length() != 1 || !Character.isDigit(g.charAt(0)))
            return new Problem("GUBUN_INVALID", "구성원 구분 값 오류: " + r.gubun());
        if (r.status() == null || r.status() < 1 || r.status() > 5)
            return new Problem("STATUS_INVALID", "구성원 상태 값 오류: " + r.status());
        return null;
    }

    /** 구분 → 직위코드(3자리). 구분 1~6 → "001"~"006", 0(상태모름) → "000". 매핑 테이블화 전까지의 기본 규칙. */
    public static String posiCode(String gubun) { return "00" + gubun.trim(); }

    /** Y_STATUS와 같은 근무구분 코드: 1 재학, 2 휴학, 3 졸업, 4 제적, 5 수료. (구분을 모를 때의 기본값) */
    public static String wgCode(Integer status) {
        if (status == null) return "1";
        return (status >= 1 && status <= 5) ? String.valueOf(status) : "1";
    }

    /** 졸업(3)·제적(4)·수료(5)는 퇴직 계열이다. */
    public static boolean isRetired(Integer status) { return status != null && status >= 3 && status <= 5; }

    /**
     * 구성원 기준 WG_CODE(TB_WORKGUBUN). 1~4는 Y_STATUS와 같고, 수료(5)는 학부생(Y_GUBUN=5)이면 "5", 그 외는 "6".
     * 학부생 수료는 퇴직이 아니다(퇴직일 없음, 삭제 대상 아님).
     */
    public static String wgCode(MemberRow r) {
        if (r.status() != null && r.status() == 5)
            return "5".equals(Values.trimToNull(r.gubun())) ? "5" : "6";
        return wgCode(r.status());
    }

    /** 퇴직 계열: 졸업(3), 제적(4), 학부생 외 수료(6). */
    public static boolean isRetired(MemberRow r) {
        String wg = wgCode(r);
        return "3".equals(wg) || "4".equals(wg) || "6".equals(wg);
    }

    /** 변경 감지용 해시. 타깃에 반영되는 필드(상태 포함)로 계산한다. */
    public static String hash(MemberRow r) { return hash(r, ""); }

    /** salt가 있으면 해시에 섞는다(매핑 규칙이 바뀌면 salt를 바꿔 전체를 다시 반영시키기 위함). */
    public static String hash(MemberRow r, String salt) {
        String[] f = {r.campus(), r.level1(), r.level1Name(), r.level2(), r.level2Name(), r.gubun(), r.gubunName(),
                r.name(), r.key(), String.valueOf(r.status())};
        StringBuilder sb = new StringBuilder();
        for (String s : f) sb.append(s == null ? "" : s.trim()).append('\u0001');
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder h = new StringBuilder();
            for (byte b : d) h.append(String.format("%02x", b));
            return h.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
