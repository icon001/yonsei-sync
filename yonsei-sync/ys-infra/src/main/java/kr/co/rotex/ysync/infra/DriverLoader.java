package kr.co.rotex.ysync.infra;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/** 외부 폴더의 JDBC jar를 격리 ClassLoader로 로드한다. 폴더당 한 번만 로드해 재사용. */
public final class DriverLoader {
    private final Map<String, ClassLoader> cache = new HashMap<>();

    /** dir에 jar가 없으면 앱 classpath(번들 드라이버/개발 환경)를 사용한다. */
    private synchronized ClassLoader loaderFor(File dir) throws Exception {
        String k = dir.getAbsolutePath();
        ClassLoader c = cache.get(k);
        if (c != null) return c;
        File[] jars = dir.listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".jar"));
        if (jars == null || jars.length == 0) {
            c = DriverLoader.class.getClassLoader();
        } else {
            List<URL> urls = new ArrayList<>();
            for (File j : jars) urls.add(j.toURI().toURL());
            c = new URLClassLoader(urls.toArray(new URL[0]), DriverLoader.class.getClassLoader());
        }
        cache.put(k, c);
        return c;
    }

    public Connection connect(File dir, String driverClass, String url, String user, String password) throws Exception {
        Driver d;
        try {
            d = (Driver) Class.forName(driverClass, true, loaderFor(dir)).getDeclaredConstructor().newInstance();
        } catch (ClassNotFoundException e) {
            throw new DriverNotFoundException(driverClass, dir, e);
        }
        Properties p = new Properties();
        p.setProperty("user", user);
        p.setProperty("password", password);
        Connection c = d.connect(url, p);
        if (c == null) throw new SQLException("드라이버가 URL을 받아들이지 않음: " + url);
        return c;
    }

    public static final class DriverNotFoundException extends Exception {
        public DriverNotFoundException(String cls, File dir, Throwable cause) {
            super("JDBC 드라이버 클래스를 찾을 수 없음: " + cls + " (폴더: " + dir + ")", cause);
        }
    }
}
