package kr.co.rotex.ysync.poc;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * PoC 1-5: 드라이버 jar를 외부 폴더에서 격리 ClassLoader로 로드한다.
 * DriverManager는 호출자 ClassLoader 밖의 드라이버를 거부하므로 Driver 인스턴스를 직접 만들어 connect() 한다.
 */
public final class DriverLoader {
    private final URLClassLoader loader;

    public DriverLoader(File dir) throws Exception {
        List<URL> urls = new ArrayList<>();
        File[] jars = dir.listFiles((d, n) -> n.toLowerCase().endsWith(".jar"));
        if (jars == null || jars.length == 0) {
            throw new IllegalStateException("드라이버 jar 없음: " + dir.getAbsolutePath());
        }
        for (File j : jars) urls.add(j.toURI().toURL());
        this.loader = new URLClassLoader(urls.toArray(new URL[0]), DriverLoader.class.getClassLoader());
    }

    public Connection connect(String driverClass, String url, String user, String password) throws Exception {
        Driver d = (Driver) Class.forName(driverClass, true, loader).getDeclaredConstructor().newInstance();
        Properties p = new Properties();
        p.setProperty("user", user);
        p.setProperty("password", password);
        Connection c = d.connect(url, p);
        if (c == null) throw new SQLException("드라이버가 URL을 받아들이지 않음: " + driverClass);
        return c;
    }

    public ClassLoader classLoader() { return loader; }
}
