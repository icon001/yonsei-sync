package kr.co.rotex.ysync.batch;

import kr.co.rotex.ysync.core.JobKind;
import kr.co.rotex.ysync.core.JobResult;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class BatchTest {

    @Test
    void untilNext_todayIfNotPassed() {
        var now = LocalDateTime.of(2026, 1, 1, 1, 0);
        assertThat(SchedulerService.untilNext(now, LocalTime.of(2, 0))).isEqualTo(Duration.ofHours(1));
    }

    @Test
    void untilNext_tomorrowIfPassedOrEqual() {
        var now = LocalDateTime.of(2026, 1, 1, 2, 0);
        assertThat(SchedulerService.untilNext(now, LocalTime.of(2, 0))).isEqualTo(Duration.ofHours(24));
        var later = LocalDateTime.of(2026, 1, 1, 23, 0);
        assertThat(SchedulerService.untilNext(later, LocalTime.of(2, 0))).isEqualTo(Duration.ofHours(3));
    }

    @Test
    void runner_skipsOverlappingRun() throws Exception {
        JobRunner runner = new JobRunner();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Job slow = new Job() {
            public JobKind kind() { return JobKind.MEMBER_DAILY; }
            public JobResult run() throws Exception {
                entered.countDown();
                release.await(5, TimeUnit.SECONDS);
                return new JobResult(kind(), LocalDateTime.now(), LocalDateTime.now(), 1, 1, 0, 0, "ok");
            }
        };
        Thread t = new Thread(() -> runner.run(slow));
        t.start();
        assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(runner.isRunning(JobKind.MEMBER_DAILY)).isTrue();
        JobResult second = runner.run(slow);
        assertThat(second.message()).isEqualTo("이미 실행 중");
        release.countDown();
        t.join(3000);
        assertThat(runner.isRunning(JobKind.MEMBER_DAILY)).isFalse();
        assertThat(runner.lastResult(JobKind.MEMBER_DAILY).message()).isEqualTo("ok");
    }

    @Test
    void runner_absorbsExceptionAndNotifies() {
        JobRunner runner = new JobRunner();
        AtomicInteger notified = new AtomicInteger();
        runner.addListener(r -> notified.incrementAndGet());
        Job bad = new Job() {
            public JobKind kind() { return JobKind.CARD_REALTIME; }
            public JobResult run() { throw new IllegalStateException("boom"); }
        };
        JobResult r = runner.run(bad);
        assertThat(r.success()).isFalse();
        assertThat(r.message()).contains("boom");
        assertThat(notified.get()).isEqualTo(1);
        assertThat(runner.isRunning(JobKind.CARD_REALTIME)).isFalse();
    }

    @Test
    void keyedLock_blocksSameKeyOnly() {
        KeyedLock l = new KeyedLock();
        assertThat(l.tryLock("A")).isTrue();
        assertThat(l.tryLock("A")).isFalse();
        assertThat(l.tryLock("B")).isTrue();
        l.unlock("A");
        assertThat(l.tryLock("A")).isTrue();
    }

    @Test
    void scheduler_pollsRealtimeAndRespectsPause() throws Exception {
        JobRunner runner = new JobRunner();
        SchedulerService s = new SchedulerService(runner);
        AtomicInteger n = new AtomicInteger();
        s.register(new Job() {
            public JobKind kind() { return JobKind.CARD_REALTIME; }
            public JobResult run() {
                n.incrementAndGet();
                return new JobResult(kind(), LocalDateTime.now(), LocalDateTime.now(), 0, 0, 0, 0, "tick");
            }
        });
        s.start(LocalTime.of(3, 0), 1);
        Thread.sleep(2500);
        s.setPaused(true);
        int at = n.get();
        assertThat(at).isGreaterThanOrEqualTo(1);
        Thread.sleep(1500);
        assertThat(n.get()).isEqualTo(at);
        s.stop();
    }
}
