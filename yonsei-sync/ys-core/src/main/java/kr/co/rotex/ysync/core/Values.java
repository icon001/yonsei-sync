package kr.co.rotex.ysync.core;

/** Oracle/Tibero는 빈 문자열을 NULL로 취급하고 MSSQL은 아니므로, 두 경우 모두 "값 없음"으로 본다. */
public final class Values {
    private Values() {}

    public static boolean blank(String s) { return s == null || s.trim().isEmpty(); }

    public static String trimToNull(String s) { return blank(s) ? null : s.trim(); }

    public static String nvl(String s, String d) { return blank(s) ? d : s.trim(); }
}
