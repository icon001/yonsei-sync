package kr.co.rotex.ysync.batch;

import kr.co.rotex.ysync.core.JobKind;
import kr.co.rotex.ysync.core.JobResult;

/** 스케줄러가 실행하는 작업. 구현체(변환 로직)는 3단계에서 추가한다. */
public interface Job {
    JobKind kind();

    JobResult run() throws Exception;

    /** 증분 기준을 무시하고 전체를 다시 연동한다. 기본은 {@link #run()}과 같다. */
    default JobResult runFull() throws Exception { return run(); }
}
