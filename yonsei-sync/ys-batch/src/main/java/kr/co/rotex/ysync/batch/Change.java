package kr.co.rotex.ysync.batch;

/** 연동으로 바뀐 내용 1건. target=EMPLOYEE/CARD/PERMISSION, action=INSERT/UPDATE/DELETE/COPY 등. */
record Change(String key, String target, String action, String detail) { }
