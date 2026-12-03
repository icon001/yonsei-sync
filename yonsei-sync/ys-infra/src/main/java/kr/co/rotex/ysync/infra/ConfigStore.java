package kr.co.rotex.ysync.infra;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** 설정 JSON 읽기·쓰기. 쓰기는 임시 파일 작성 후 이동하여 중간 손상을 막는다. */
public final class ConfigStore {
    private static final ObjectMapper OM = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path file;

    public ConfigStore(Path file) { this.file = file; }

    public AppConfig load() throws IOException {
        if (!Files.exists(file)) return new AppConfig();
        return OM.readValue(file.toFile(), AppConfig.class);
    }

    public void save(AppConfig cfg) throws IOException {
        Path abs = file.toAbsolutePath();
        Files.createDirectories(abs.getParent());
        Path tmp = abs.resolveSibling(abs.getFileName() + ".tmp");
        OM.writeValue(tmp.toFile(), cfg);
        try {
            Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public Path path() { return file; }
}
