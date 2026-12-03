package kr.co.rotex.ysync.infra;

import kr.co.rotex.ysync.core.SourceDbType;

/** 소스 DB별 SQL 차이 흡수(행 제한, 접속 확인 쿼리). */
public interface SourceDialect {
    /** select는 "SELECT ..."로 시작해야 한다. */
    String limit(String select, int n);

    String probeSql();

    static SourceDialect of(SourceDbType t) {
        return switch (t) {
            case MSSQL -> new SourceDialect() {
                public String limit(String s, int n) { return "SELECT TOP " + n + " " + s.substring(6).stripLeading(); }
                public String probeSql() { return "SELECT 1"; }
            };
            case TIBERO, ORACLE -> new SourceDialect() {
                public String limit(String s, int n) { return "SELECT * FROM (" + s + ") WHERE ROWNUM <= " + n; }
                public String probeSql() { return "SELECT 1 FROM DUAL"; }
            };
        };
    }
}
