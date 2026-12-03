package kr.co.rotex.ysync.app;

import kr.co.rotex.ysync.batch.Job;
import kr.co.rotex.ysync.batch.JobRunner;
import kr.co.rotex.ysync.batch.CardRealtimeJob;
import kr.co.rotex.ysync.batch.MemberDailyJob;
import kr.co.rotex.ysync.infra.DbConnector;
import kr.co.rotex.ysync.batch.SchedulerService;
import kr.co.rotex.ysync.core.JobKind;
import kr.co.rotex.ysync.core.JobResult;
import kr.co.rotex.ysync.infra.AppConfig;
import kr.co.rotex.ysync.infra.ConfigStore;
import kr.co.rotex.ysync.infra.ConnectionTester;
import kr.co.rotex.ysync.infra.DriverLoader;
import kr.co.rotex.ysync.infra.SecretCipher;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.LocalTime;

/** 앱 전역 객체 묶음. 설치 폴더(ysync.home, 기본 현재 폴더) 기준으로 config/·logs/ 를 사용한다. */
public final class AppContext {
    public final Path home;
    public final ConfigStore configStore;
    public final SecretCipher cipher = new SecretCipher();
    public final DriverLoader driverLoader = new DriverLoader();
    public final ConnectionTester tester = new ConnectionTester(driverLoader, cipher);
    public final DbConnector connector = new DbConnector(driverLoader, cipher, this::driverDir);
    public final JobRunner runner = new JobRunner();
    public final SchedulerService scheduler = new SchedulerService(runner);
    private volatile AppConfig config;

    public AppContext() throws IOException {
        this.home = Path.of(System.getProperty("ysync.home", ".")).toAbsolutePath().normalize();
        this.configStore = new ConfigStore(home.resolve("config").resolve("ysync.json"));
        this.config = configStore.load();
        scheduler.register(new MemberDailyJob(this::config, connector));
        scheduler.register(new CardRealtimeJob(this::config, connector));
    }

    public AppConfig config() { return config; }

    public File driverDir() {
        File d = new File(config.driverDir);
        return d.isAbsolute() ? d : home.resolve(config.driverDir).toFile();
    }

    /** 설정을 저장하고 스케줄을 다시 건다. */
    public void apply(AppConfig c) throws IOException {
        LocalTime t = LocalTime.parse(c.dailyTime);   // 형식 오류면 저장 전에 예외
        configStore.save(c);
        this.config = c;
        scheduler.reschedule(t, c.pollSeconds);
    }

    public void start() {
        scheduler.start(LocalTime.parse(config.dailyTime), config.pollSeconds);
    }

    /** 변환 로직이 구현되기 전까지 쓰는 빈 작업. */
    static final class StubJob implements Job {
        private final JobKind kind;
        StubJob(JobKind k) { this.kind = k; }
        public JobKind kind() { return kind; }
        public JobResult run() {
            LocalDateTime n = LocalDateTime.now();
            return new JobResult(kind, n, n, 0, 0, 0, 0, "골격 단계: 변환 로직 미구현");
        }
    }
}
