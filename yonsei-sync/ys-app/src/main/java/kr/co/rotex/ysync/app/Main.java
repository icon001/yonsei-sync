package kr.co.rotex.ysync.app;

import com.formdev.flatlaf.FlatLightLaf;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * 진입점. 트레이 아이콘으로 상주하고, 더블클릭/메뉴로 화면을 연다.
 * 옵션: --show(시작 시 화면 표시), --selftest(트레이 없이 구성 확인 후 종료).
 */
public final class Main {
    private static final Logger log = LoggerFactory.getLogger(Main.class);
    private static FileLock instanceLock;   // 참조 유지(GC로 해제 방지)

    public static void main(String[] args) throws Exception {
        boolean show = false, selftest = false;
        for (String a : args) {
            if (a.equals("--show")) show = true;
            if (a.equals("--selftest")) selftest = true;
        }
        AppContext ctx = new AppContext();

        if (selftest) {
            ctx.start();
            System.out.println("selftest ok: home=" + ctx.home + " source=" + ctx.config().sourceType);
            ctx.scheduler.stop();
            return;
        }
        if (!acquireSingleInstance(ctx.home)) {
            log.warn("이미 실행 중인 인스턴스가 있어 종료합니다.");
            System.exit(2);
        }
        FlatLightLaf.setup();
        final boolean showNow = show;
        SwingUtilities.invokeAndWait(() -> {
            MainFrame frame = new MainFrame(ctx);
            ctx.start();
            installTray(ctx, frame);
            if (showNow || !SystemTray.isSupported()) frame.setVisible(true);
        });
        log.info("시작: home={}", ctx.home);
        LogCleaner.start(ctx.home.resolve("logs"));   // 30일 지난 로그 파일 자동 삭제
    }

    private static boolean acquireSingleInstance(Path home) throws IOException {
        Files.createDirectories(home.resolve("config"));
        FileChannel ch = FileChannel.open(home.resolve("config").resolve(".lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        instanceLock = ch.tryLock();
        return instanceLock != null;
    }

    private static void installTray(AppContext ctx, MainFrame frame) {
        if (!SystemTray.isSupported()) { log.warn("SystemTray 미지원 - 창 모드"); return; }
        BufferedImage img = AppIcon.image(64);

        PopupMenu menu = new PopupMenu();
        MenuItem open = new MenuItem("화면보기");
        MenuItem exit = new MenuItem("종료");
        open.addActionListener(e -> showFrame(frame));
        exit.addActionListener(e -> {
            ctx.scheduler.stop();
            System.exit(0);
        });
        menu.add(open);
        menu.addSeparator();
        menu.add(exit);

        TrayIcon ti = new TrayIcon(img, "연세대 연동 - " + frame.summary(), menu);
        ti.setImageAutoSize(true);
        ti.addActionListener(e -> showFrame(frame));   // 더블클릭
        ctx.runner.addListener(r -> ti.setToolTip("연세대 연동 - " + frame.summary()));
        try {
            SystemTray.getSystemTray().add(ti);
        } catch (AWTException e) {
            log.error("트레이 등록 실패", e);
            frame.setVisible(true);
        }
    }

    private static void showFrame(MainFrame f) {
        f.setVisible(true);
        f.setExtendedState(JFrame.NORMAL);
        f.toFront();
    }
}
