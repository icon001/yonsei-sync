package kr.co.rotex.ysync.core;

import java.time.LocalDateTime;

/** 1회 실행 결과. */
public record JobResult(JobKind kind, LocalDateTime startedAt, LocalDateTime finishedAt,
                        int read, int ok, int error, int skipped, String message) {

    public boolean success() { return error == 0; }

    public static JobResult skipped(JobKind k, String why) {
        LocalDateTime n = LocalDateTime.now();
        return new JobResult(k, n, n, 0, 0, 0, 0, why);
    }
}
