package kr.co.rotex.ysync.infra;

import kr.co.rotex.ysync.core.SourceDbType;

import java.io.File;
import java.sql.Connection;
import java.util.function.Supplier;

/** 설정으로부터 소스/타깃 접속을 연다. 비밀번호 복호화와 드라이버 클래스 기본값 처리를 한 곳에 모은다. */
public final class DbConnector {
    private final DriverLoader loader;
    private final SecretCipher cipher;
    private final Supplier<File> driverDir;

    public DbConnector(DriverLoader loader, SecretCipher cipher, Supplier<File> driverDir) {
        this.loader = loader;
        this.cipher = cipher;
        this.driverDir = driverDir;
    }

    public Connection openSource(AppConfig c) throws Exception {
        String cls = c.source.driverClass == null || c.source.driverClass.isBlank()
                ? c.sourceType.defaultDriverClass() : c.source.driverClass;
        return loader.connect(driverDir.get(), cls, c.source.url, c.source.user, cipher.decrypt(c.source.passwordEnc));
    }

    public Connection openTarget(AppConfig c) throws Exception {
        String cls = c.target.driverClass == null || c.target.driverClass.isBlank()
                ? SourceDbType.MSSQL.defaultDriverClass() : c.target.driverClass;
        return loader.connect(driverDir.get(), cls, c.target.url, c.target.user, cipher.decrypt(c.target.passwordEnc));
    }
}
