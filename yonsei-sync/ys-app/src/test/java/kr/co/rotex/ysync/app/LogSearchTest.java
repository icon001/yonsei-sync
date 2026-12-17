package kr.co.rotex.ysync.app;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LogSearchTest {
    @TempDir Path dir;

    private Path write(String name, String... lines) throws IOException {
        return Files.write(dir.resolve(name), List.of(lines));
    }

    @Test
    void findsEntriesAcrossFilesInOrderWithContinuationLines() throws IOException {
        Path a = write("ysync20260101.log",
                "2026-01-01 09:00:00.000 INFO  [t] ysync.change - 변경 1001 [CARD/INSERT] 신규 카드: CA_CARDNO=AAAA1111",
                "2026-01-01 09:00:01.000 INFO  [t] ysync.change - 변경 2002 [CARD/INSERT] 신규 카드: CA_CARDNO=BBBB2222");
        Path b = write("ysync20260102.log",
                "2026-01-02 09:00:00.000 WARN  [t] x - 연동 오류 1001 DB_ERROR: 실패",
                "  at example",
                "2026-01-02 09:00:01.000 INFO  [t] x - 다른 줄");

        AdminPanels.Found byMember = AdminPanels.search(List.of(a, b), "1001", 0);
        assertThat(byMember.count()).isEqualTo(2);
        assertThat(byMember.text().lines()).hasSize(3).first().asString().startsWith("2026-01-01");

        assertThat(AdminPanels.search(List.of(a, b), "bbbb2222", 0).count()).isEqualTo(1);   // 대소문자 무시
        assertThat(AdminPanels.search(List.of(a, b), "1001", 1).count()).isEqualTo(1);       // 경고 이상
        assertThat(AdminPanels.search(List.of(a, b), "9999", 0).count()).isZero();
    }
}
