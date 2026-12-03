package kr.co.rotex.ysync.core;

/** 작업 종류. 일배치(Y_MEMBER)와 실시간(Y_MCARDTYPE). */
public enum JobKind {
    MEMBER_DAILY("Y_MEMBER 일배치"),
    CARD_REALTIME("Y_MCARDTYPE 실시간");

    private final String label;

    JobKind(String l) { this.label = l; }

    public String label() { return label; }
}
