package kr.co.rotex.ysync.app;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** logs 폴더의 ysyncYYYYMMDD.log 중 보관 일수를 넘은 파일을 삭제한다. 시작할 때 한 번, 이후 6시간마다. */
final class LogCleaner {
    static final int KEEP_DAYS = 30;
    private static final Logger log = LoggerFactory.getLogger(LogCleaner.class);
    private static final Pattern NAME = Pattern.compile("ysync(\\d{8})\\.log");

    private LogCleaner() { }

    static void start(Path logDir) {
        ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "log-cleaner");
            t.setDaemon(true);
            return t;
        });
        ex.scheduleWithFixedDelay(() -> purge(logDir, KEEP_DAYS, LocalDate.now()), 0, 6, TimeUnit.HOURS);
    }

    /** @return 삭제한 파일 수 */
    static int purge(Path dir, int keepDays, LocalDate today) {
        int n = 0;
        if (!Files.isDirectory(dir)) return 0;
        LocalDate limit = today.minusDays(keepDays);
        try (java.util.stream.Stream<Path> st = Files.list(dir)) {
            for (Path f : (Iterable<Path>) st::iterator) {
                Matcher m = NAME.matcher(f.getFileName().toString());
                if (!m.matches()) continue;
                try {
                    LocalDate d = LocalDate.parse(m.group(1), DateTimeFormatter.BASIC_ISO_DATE);
                    if (d.isBefore(limit) && Files.deleteIfExists(f)) { n++; log.info("오래된 로그 파일 삭제: {}", f.getFileName()); }
                } catch (Exception e) {
                    log.warn("로그 파일 삭제 실패: {}", f.getFileName(), e);
                }
            }
        } catch (IOException e) {
            log.warn("로그 폴더 정리 실패", e);
        }
        return n;
    }
}
