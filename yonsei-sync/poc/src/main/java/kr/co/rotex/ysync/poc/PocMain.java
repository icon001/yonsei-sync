package kr.co.rotex.ysync.poc;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileInputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Properties;
import javax.swing.*;

/**
 * PoC 진입점. 사용: java -cp target/classes kr.co.rotex.ysync.poc.PocMain [source|target|tray|all]
 * - source: 격리 ClassLoader로 드라이버 로드 -> 소스 뷰 조회 (PoC 1-1/1-2/1-5)
 * - target: 타깃 MSSQL Upsert(MERGE) + 롤백 검증 (PoC 1-3)
 * - tray  : SystemTray 아이콘/더블클릭/메뉴 (PoC 1-4)
 */
public class PocMain {
    static Properties cfg;

    public static void main(String[] args) throws Exception {
        cfg = new Properties();
        try (FileInputStream in = new FileInputStream("config/poc.properties")) { cfg.load(new java.io.InputStreamReader(in, "UTF-8")); }
        String cmd = args.length > 0 ? args[0] : "all";
        System.out.println("java.version=" + System.getProperty("java.version"));
        if (cmd.equals("source") || cmd.equals("all")) source();
        if (cmd.equals("target") || cmd.equals("all")) target();
        if (cmd.equals("tray") || cmd.equals("all")) tray(args.length > 1 ? Integer.parseInt(args[1]) : 4);
    }

    /** 소스 DB 방언: 행 제한 구문만 다르다(실제 구현에서는 SourceDialect 인터페이스로 분리). */
    static String limitSql(String type, String select, int n) {
        switch (type) {
            case "MSSQL":  return "SELECT TOP " + n + " " + select.substring(7);
            default:       return "SELECT * FROM (" + select + ") WHERE ROWNUM <= " + n; // TIBERO/ORACLE
        }
    }

    static void source() throws Exception {
        System.out.println("== [1-1/1-2/1-5] 소스 조회 (type=" + cfg.getProperty("source.type") + ")");
        DriverLoader dl = new DriverLoader(new File(cfg.getProperty("driver.dir")));
        try (Connection c = dl.connect(cfg.getProperty("source.driverClass"), cfg.getProperty("source.url"),
                cfg.getProperty("source.user"), cfg.getProperty("source.password"))) {
            System.out.println("driver loaded by: " + c.getClass().getClassLoader().getClass().getSimpleName()
                    + " (app loader에는 없음: " + appLoaderHas(cfg.getProperty("source.driverClass")) + ")");
            // 증분 조회: Y_UPDT > 기준시각 (VARCHAR(14) 문자열 비교)
            String sql = limitSql(cfg.getProperty("source.type"),
                    "SELECT Y_YEY, Y_NAME, Y_LEVEL2_NAME, Y_STATUS, Y_UPDT FROM Y_MEMBER WHERE Y_UPDT > ? ORDER BY Y_UPDT, Y_YEY", 5);
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, "20260914000000");
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        System.out.printf("  %s | %s | %s | st=%d | %s%n", rs.getString(1), rs.getString(2),
                                rs.getString(3), rs.getInt(4), rs.getString(5));
                    }
                }
            }
            // 빈 문자열 vs NULL (Oracle/Tibero는 ''을 NULL로 취급 -> 변환 로직은 둘 다 "값 없음"으로 처리해야 함)
            try (PreparedStatement ps = c.prepareStatement("SELECT Y_YEY, Y_CARDNO FROM Y_MEMBER WHERE Y_YEY = ?")) {
                ps.setString(1, "S200000001");
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        String v = rs.getString(2);
                        System.out.println("  Y_CARDNO null? " + (v == null) + " / empty? " + (v != null && v.isEmpty()));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM Y_MCARDTYPE WHERE M_UPDT > ?")) {
                ps.setString(1, "20260920000000");
                try (ResultSet rs = ps.executeQuery()) { rs.next(); System.out.println("  Y_MCARDTYPE 증분(>20260920) = " + rs.getInt(1)); }
            }
        }
        System.out.println("  OK");
    }

    static boolean appLoaderHas(String cls) {
        try { Class.forName(cls, false, PocMain.class.getClassLoader()); return true; } catch (Throwable t) { return false; }
    }

    static void target() throws Exception {
        System.out.println("== [1-3] 타깃 Upsert (MERGE, 트랜잭션, 한글) — 결과는 롤백하여 DB를 변경하지 않음");
        DriverLoader dl = new DriverLoader(new File(cfg.getProperty("driver.dir")));
        try (Connection c = dl.connect(cfg.getProperty("source.driverClass"), cfg.getProperty("target.url"),
                cfg.getProperty("target.user"), cfg.getProperty("target.password"))) {
            c.setAutoCommit(false);
            String merge = "MERGE TB_COMPANY AS t USING (SELECT ? AS g, ? AS c, ? AS j, ? AS d) AS s "
                    + "ON t.GROUP_CODE=s.g AND t.CO_COMPANYCODE=s.c AND t.CO_JIJUMCODE=s.j AND t.CO_DEPARTCODE=s.d "
                    + "WHEN MATCHED THEN UPDATE SET CO_NAME=? "
                    + "WHEN NOT MATCHED THEN INSERT (GROUP_CODE,CO_COMPANYCODE,CO_JIJUMCODE,CO_DEPARTCODE,CO_NAME) VALUES (s.g,s.c,s.j,s.d,?);";
            try (PreparedStatement ps = c.prepareStatement(merge)) {
                for (int i = 0; i < 2; i++) { // 같은 키 2회: 1회째 insert, 2회째 update
                    ps.setString(1, "1234567890"); ps.setString(2, "901"); ps.setString(3, "000"); ps.setString(4, "000");
                    ps.setString(5, "공과대학(갱신" + i + ")"); ps.setString(6, "공과대학(신규)");
                    ps.addBatch(); ps.executeBatch();
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT CO_NAME FROM TB_COMPANY WHERE GROUP_CODE='1234567890' AND CO_COMPANYCODE='901'");
                 ResultSet rs = ps.executeQuery()) {
                rs.next(); System.out.println("  TB_COMPANY(901).CO_NAME = " + rs.getString(1));
            }
            c.rollback();
            try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM TB_COMPANY WHERE CO_COMPANYCODE='901'");
                 ResultSet rs = ps.executeQuery()) {
                rs.next(); System.out.println("  rollback 후 건수 = " + rs.getInt(1) + " (0이면 정상)");
            }
        }
        System.out.println("  OK");
    }

    static void tray(int seconds) throws Exception {
        System.out.println("== [1-4] SystemTray");
        if (!SystemTray.isSupported()) { System.out.println("  SystemTray 미지원"); return; }
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(0x1F6FEB)); g.fillOval(1, 1, 14, 14); g.dispose();

        JFrame[] frame = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> {
            frame[0] = new JFrame("Yonsei Sync (PoC)");
            frame[0].setDefaultCloseOperation(JFrame.HIDE_ON_CLOSE); // X = 트레이로 숨김
            frame[0].add(new JLabel("  현황 / 환경설정 / 연동내역 (PoC)  "));
            frame[0].pack();
        });
        PopupMenu menu = new PopupMenu();
        MenuItem show = new MenuItem("화면보기");
        MenuItem exit = new MenuItem("종료");
        show.addActionListener(e -> frame[0].setVisible(true));
        exit.addActionListener(e -> System.exit(0));
        menu.add(show); menu.addSeparator(); menu.add(exit);
        TrayIcon ti = new TrayIcon(img, "Yonsei Sync - 일배치: -, 실시간: -", menu);
        ti.setImageAutoSize(true);
        ti.addActionListener(e -> frame[0].setVisible(true)); // 더블클릭
        SystemTray.getSystemTray().add(ti);
        System.out.println("  트레이 아이콘 등록: " + SystemTray.getSystemTray().getTrayIcons().length + "개, 크기=" + SystemTray.getSystemTray().getTrayIconSize());
        ti.displayMessage("Yonsei Sync", "PoC 트레이 실행됨", TrayIcon.MessageType.INFO);
        if (seconds > 0) {
            Thread.sleep(seconds * 1000L);
            SystemTray.getSystemTray().remove(ti);
            System.out.println("  OK (자동 종료)");
            System.exit(0);
        }
    }
}
