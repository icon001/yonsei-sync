package kr.co.rotex.ysync.core;

/** Y_MEMBER 한 행(문자열로 읽은 원본값). key는 학번/교번(규격서 Y_YEY). */
public record MemberRow(String campus, String level1, String level1Name, String level2, String level2Name,
                        String gubun, String gubunName, String name, String key, Integer status, String updt) {
}
