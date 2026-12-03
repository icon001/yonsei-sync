package kr.co.rotex.ysync.batch;

import kr.co.rotex.ysync.core.JobKind;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** 일배치(매일 HH:mm)와 실시간(짧은 주기 폴링)을 스케줄한다. 설정 변경 시 reschedule로 다시 건다. */
public final class SchedulerService {
    private static final Logger log = LoggerFactory.getLogger(SchedulerService.class);

    private final JobRunner runner;
    private final Map<JobKind, Job> jobs = new EnumMap<>(JobKind.class);
    private final ScheduledExecutorService pool = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "ysync-sched");
        t.setDaemon(true);
        return t;
    });
    private ScheduledFuture<?> daily;
    private ScheduledFuture<?> poll;
    private volatile boolean paused;
    private volatile LocalTime dailyAt = LocalTime.of(2, 0);
    private volatile int pollSeconds = 5;
    private volatile boolean started;
    /** 전체실행 중에는 실시간 폴링을 잠시 멈춘다. */
    private volatile boolean fullRunning;

    public SchedulerService(JobRunner runner) { this.runner = runner; }

    public void register(Job job) { jobs.put(job.kind(), job); }

    /** now 이후 다음 at 시각까지의 대기 시간. at이 이미 지났으면 내일. */
    public static Duration untilNext(LocalDateTime now, LocalTime at) {
        LocalDateTime next = now.toLocalDate().atTime(at);
        if (!next.isAfter(now)) next = next.plusDays(1);
        return Duration.between(now, next);
    }

    public synchronized void start(LocalTime dailyAt, int pollSeconds) {
        this.started = true;
        reschedule(dailyAt, pollSeconds);
    }

    public synchronized void reschedule(LocalTime dailyAt, int pollSeconds) {
        if (pollSeconds < 1) throw new IllegalArgumentException("pollSeconds >= 1");
        this.dailyAt = dailyAt;
        this.pollSeconds = pollSeconds;
        cancel(daily);
        cancel(poll);
        if (!started) return;
        scheduleDaily();
        poll = pool.scheduleWithFixedDelay(() -> fire(JobKind.CARD_REALTIME), pollSeconds, pollSeconds, TimeUnit.SECONDS);
        log.info("스케줄 설정: 일배치 {}, 실시간 {}초", dailyAt, pollSeconds);
    }

    private void scheduleDaily() {
        long ms = untilNext(LocalDateTime.now(), dailyAt).toMillis();
        daily = pool.schedule(() -> {
            try { fire(JobKind.MEMBER_DAILY); } finally { synchronized (this) { if (started) scheduleDaily(); } }
        }, ms, TimeUnit.MILLISECONDS);
    }

    private void fire(JobKind k) {
        if (paused) return;
        if (fullRunning && k == JobKind.CARD_REALTIME) return;
        Job j = jobs.get(k);
        if (j == null) return;
        try { runner.run(j); } catch (Throwable t) { log.error("스케줄 실행 오류 {}", k, t); }
    }

    /** 화면의 "지금 실행" 버튼용. 일시정지와 무관하게 별도 스레드에서 실행. */
    public void runNow(JobKind k) {
        Job j = jobs.get(k);
        if (j != null) pool.execute(() -> runner.run(j));
    }

    /**
     * "실시간 전체실행": 실시간 폴링을 멈추고(진행 중인 폴링이 끝나길 기다린 뒤) 테이블 전체를 연동하고, 끝나면 폴링을 재개한다.
     * 이미 전체실행 중이면 무시한다.
     */
    public void runFull(JobKind k) {
        Job j = jobs.get(k);
        if (j == null || fullRunning) return;
        fullRunning = true;
        pool.execute(() -> {
            try {
                Job full = new Job() {
                    @Override public JobKind kind() { return j.kind(); }
                    @Override public kr.co.rotex.ysync.core.JobResult run() throws Exception { return j.runFull(); }
                };
                for (int i = 0; i < 120; i++) {      // 진행 중인 폴링이 끝날 때까지 최대 60초 대기
                    if (!runner.isRunning(k)) {
                        kr.co.rotex.ysync.core.JobResult r = runner.run(full);
                        if (!"이미 실행 중".equals(r.message())) return;
                    }
                    try { Thread.sleep(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                }
                log.warn("{} 전체실행: 진행 중인 작업이 끝나지 않아 실행하지 못했습니다", k);
            } catch (Throwable t) {
                log.error("전체실행 오류 {}", k, t);
            } finally {
                fullRunning = false;
            }
        });
    }

    public boolean isFullRunning() { return fullRunning; }

    public void setPaused(boolean p) { this.paused = p; }

    public boolean isPaused() { return paused; }

    public synchronized void stop() {
        started = false;
        cancel(daily);
        cancel(poll);
        pool.shutdown();
    }

    private static void cancel(ScheduledFuture<?> f) { if (f != null) f.cancel(false); }
}
