package kr.co.rotex.ysync.batch;

import kr.co.rotex.ysync.core.JobKind;
import kr.co.rotex.ysync.core.JobResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/** 작업 1회 실행을 감싼다: 작업별 중복 실행 방지, 예외 흡수, 결과 보관·통지. */
public final class JobRunner {
    private static final Logger log = LoggerFactory.getLogger(JobRunner.class);

    private final Map<JobKind, ReentrantLock> locks = new EnumMap<>(JobKind.class);
    private final Map<JobKind, JobResult> last = new EnumMap<>(JobKind.class);
    private final CopyOnWriteArrayList<Consumer<JobResult>> listeners = new CopyOnWriteArrayList<>();

    public JobRunner() {
        for (JobKind k : JobKind.values()) locks.put(k, new ReentrantLock());
    }

    public void addListener(Consumer<JobResult> l) { listeners.add(l); }

    public boolean isRunning(JobKind k) { return locks.get(k).isLocked(); }

    public synchronized JobResult lastResult(JobKind k) { return last.get(k); }

    /** 같은 작업이 이미 실행 중이면 실행하지 않고 skipped 결과를 돌려준다. */
    public JobResult run(Job job) {
        JobKind k = job.kind();
        ReentrantLock lock = locks.get(k);
        if (!lock.tryLock()) {
            log.warn("{} 이미 실행 중 - 건너뜀", k);
            return JobResult.skipped(k, "이미 실행 중");
        }
        LocalDateTime start = LocalDateTime.now();
        JobResult r;
        try {
            r = job.run();
        } catch (Throwable t) {
            log.error("{} 실행 오류", k, t);
            r = new JobResult(k, start, LocalDateTime.now(), 0, 0, 1, 0, "오류: " + t.getMessage());
        } finally {
            lock.unlock();
        }
        synchronized (this) { last.put(k, r); }
        for (Consumer<JobResult> l : listeners) {
            try { l.accept(r); } catch (RuntimeException e) { log.warn("리스너 오류", e); }
        }
        return r;
    }
}
