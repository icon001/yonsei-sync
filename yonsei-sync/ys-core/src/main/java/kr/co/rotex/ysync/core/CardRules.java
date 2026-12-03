package kr.co.rotex.ysync.core;

import java.util.regex.Pattern;

/** Y_MCARDTYPE 변환 규칙(DB 비의존). PRD §6.3. */
public final class CardRules {
    public static final int CARDNO_MAX = 20;
    /** RF 카드번호 길이: 앞 8자리 + '*' 8자리. */
    public static final int CARDNO_LEN = 16;
    /** RF 카드번호에서 사용하는 앞자리 수. */
    private static final int RF_KEEP = 8;
    private static final Pattern PHYSICAL = Pattern.compile("^\\S+$");
    private static final Pattern DIGITS = Pattern.compile("^\\d{1,2}$");

    private CardRules() {}

    /** 카드번호 생성 결과. problem이 null이면 no를 쓴다. */
    public record Built(String no, MemberRules.Problem problem) { }

    /** 분실/정지 값 정규화: 빈 값은 정상(0)으로 본다. */
    public static String stop(CardRow r) { return Values.nvl(r.cardStop(), "0"); }

    public static boolean isMobile(CardRow r) { return "0".equals(Values.trimToNull(r.cardType())); }

    /** 카드번호를 만들기 전의 기본 검증. 반환 null이면 정상. */
    public static MemberRules.Problem validate(CardRow r) {
        if (Values.blank(r.key())) return new MemberRules.Problem("KEY_MISSING", "M_KEY가 비어 있음");
        String type = Values.trimToNull(r.cardType());
        if (!"0".equals(type) && !"1".equals(type))
            return new MemberRules.Problem("CARDTYPE_INVALID", "카드구분 값 오류: " + r.cardType());
        String auth = Values.trimToNull(r.authType());
        if (auth == null || !(auth.equals("0") || auth.equals("1") || auth.equals("2")))
            return new MemberRules.Problem("AUTHTYPE_INVALID", "인증수단 값 오류: " + r.authType());
        String stop = stop(r);
        if (!(stop.equals("0") || stop.equals("1") || stop.equals("2")))
            return new MemberRules.Problem("CARDSTOP_INVALID", "분실여부 값 오류: " + r.cardStop());
        return null;
    }

    /**
     * 카드번호(TB_CARD.CA_CARDNO) 결정. 학교가 M_CARDNO로 보내 주므로 직접 만들지 않는다.
     * <ul>
     *   <li>모바일(M_CARDTYPE=0): M_CARDNO 그대로(공백 없음, 20자 이하).</li>
     *   <li>RF(M_CARDTYPE=1): M_CARDNO의 앞 8자리만 쓰고 뒤 8자리는 '*'로 채워 16자리로 만든다.</li>
     * </ul>
     */
    public static Built cardNo(CardRow r) {
        String no = Values.trimToNull(r.cardNo());
        if (no == null) return fail("CARDNO_MISSING", "카드번호가 비어 있음");
        if (!PHYSICAL.matcher(no).matches()) return fail("CARDNO_FORMAT", "카드번호에 공백 포함: " + no);
        if (isMobile(r)) {
            if (no.length() > CARDNO_MAX) return fail("CARDNO_TOO_LONG", "카드번호가 " + CARDNO_MAX + "자 초과: " + no);
            return new Built(no, null);
        }
        if (no.length() < RF_KEEP) return fail("CARDNO_FORMAT", "RF 카드번호가 " + RF_KEEP + "자리 미만: " + no);
        return new Built(padRight(no.substring(0, RF_KEEP), CARDNO_LEN), null);
    }

    private static Built fail(String code, String msg) { return new Built(null, new MemberRules.Problem(code, msg)); }

    private static String padRight(String s, int n) { return s.length() >= n ? s : s + "*".repeat(n - s.length()); }

    /** TB_CARD.CA_GUBUN: 인증수단 기준 RF=1, 모바일(NFC)=2, BLE=3. */
    public static String gubun(CardRow r) {
        return switch (Values.nvl(r.authType(), "").trim()) {
            case "1" -> "3";
            case "0" -> "2";
            default -> "1";
        };
    }
}
