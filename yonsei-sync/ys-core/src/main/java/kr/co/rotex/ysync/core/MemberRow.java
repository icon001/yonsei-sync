package kr.co.rotex.ysync.core;

/**
 * Y_MEMBER 한 행(문자열로 읽은 원본값). key는 학번/교번(규격서 Y_YEY).
 * Y_STATUS가 NULL로 넘어오면 제적(4)으로 본다.
 */
public record MemberRow(String campus, String level1, String level1Name, String level2, String level2Name,
                        String gubun, String gubunName, String name, String key, Integer status, String updt) {
    /** Y_STATUS가 NULL일 때 적용하는 상태: 4 제적. */
    public static final int STATUS_WHEN_NULL = 4;

    public MemberRow {
        if (status == null) status = STATUS_WHEN_NULL;
    }
}
