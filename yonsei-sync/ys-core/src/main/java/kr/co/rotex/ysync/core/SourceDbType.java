package kr.co.rotex.ysync.core;

/** 소스(학사/카드발급) DB 종류. MSSQL은 개발·시험용, 운영은 TIBERO. */
public enum SourceDbType {
    TIBERO("com.tmax.tibero.jdbc.TbDriver"),
    ORACLE("oracle.jdbc.OracleDriver"),
    MSSQL("com.microsoft.sqlserver.jdbc.SQLServerDriver");

    private final String defaultDriverClass;

    SourceDbType(String d) { this.defaultDriverClass = d; }

    public String defaultDriverClass() { return defaultDriverClass; }
}
