package kr.co.rotex.ysync.core;

/** Y_MCARDTYPE 한 행. cardType 0=모바일 1=실물(현재 활성 종류), authType 0=NFC 1=BLE 2=RF, cardStop 0=정상 1=분실 2=정지. */
public record CardRow(String key, String cardType, String authType, String cardCnt, String cardNo,
                      String cardStop, String updt) {

    /** 보류 큐(YS_PENDING.PAYLOAD) 직렬화. */
    public String toPayload() {
        return String.join("\t", n(key), n(cardType), n(authType), n(cardCnt), n(cardNo), n(cardStop), n(updt));
    }

    public static CardRow fromPayload(String s) {
        String[] f = s.split("\t", -1);
        if (f.length != 7) throw new IllegalArgumentException("보류 데이터 형식 오류: " + s);
        return new CardRow(e(f[0]), e(f[1]), e(f[2]), e(f[3]), e(f[4]), e(f[5]), e(f[6]));
    }

    /** 변경 감지용 지문. */
    public String fingerprint() { return toPayload(); }

    private static String n(String s) { return s == null ? "" : s.replace('\t', ' '); }
    private static String e(String s) { return s.isEmpty() ? null : s; }
}
