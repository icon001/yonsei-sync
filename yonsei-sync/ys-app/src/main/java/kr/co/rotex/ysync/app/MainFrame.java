package kr.co.rotex.ysync.app;

import kr.co.rotex.ysync.core.JobKind;
import kr.co.rotex.ysync.core.JobResult;
import kr.co.rotex.ysync.core.SourceDbType;
import kr.co.rotex.ysync.infra.AppConfig;
import kr.co.rotex.ysync.infra.ConnectionTester;
import kr.co.rotex.ysync.infra.JdbcUrl;
import kr.co.rotex.ysync.infra.SchemaInstaller;
import kr.co.rotex.ysync.infra.SourceDialect;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.sql.Connection;
import java.time.format.DateTimeFormatter;

/** 메인 화면: 현황 / 환경설정 / 연동내역 / 오류·보류 / 로그. 3~7단계에서 내용을 채운다. */
public final class MainFrame extends JFrame {
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AppContext ctx;
    private final DefaultTableModel statusModel = new DefaultTableModel(
            new String[]{"작업", "상태", "마지막 실행", "읽음", "성공", "오류", "메시지"}, 0) {
        public boolean isCellEditable(int r, int c) { return false; }
    };
    private AdminPanels.Panel historyPanel, changePanel, errorPanel, logPanel;

    // 환경설정 입력
    private final JComboBox<SourceDbType> srcType = new JComboBox<>(SourceDbType.values());
    private final JTextField srcHost = new JTextField(20);
    private final JSpinner srcPort = new JSpinner(new SpinnerNumberModel(1433, 1, 65535, 1));
    private final JTextField srcDb = new JTextField(20);
    private final JTextField srcUser = new JTextField(16);
    private final JPasswordField srcPw = new JPasswordField(16);
    private final JTextField tgtHost = new JTextField(20);
    private final JSpinner tgtPort = new JSpinner(new SpinnerNumberModel(1433, 1, 65535, 1));
    private final JTextField tgtDb = new JTextField(20);
    private final JTextField tgtUser = new JTextField(16);
    private final JPasswordField tgtPw = new JPasswordField(16);
    private final JTextField driverDir = new JTextField(24);
    private final JTextField dailyTime = new JTextField(6);
    private final JSpinner pollSec = new JSpinner(new SpinnerNumberModel(5, 1, 3600, 1));
    private final JCheckBox dryRun = new JCheckBox("시험 모드(타깃에 쓰지 않고 로그만)");
    private final JLabel settingMsg = new JLabel(" ");

    public MainFrame(AppContext ctx) {
        super("연세대학교 모바일 학생증 연동");
        this.ctx = ctx;
        setIconImages(AppIcon.all());
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new java.awt.event.WindowAdapter() {   // X = 종료가 아니라 트레이로 숨김(종료는 트레이 메뉴)
            @Override public void windowClosing(java.awt.event.WindowEvent e) { setVisible(false); }
        });
        setSize(900, 560);
        setLocationRelativeTo(null);

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("현황", statusTab());
        tabs.addTab("환경설정", settingsTab());
        AdminPanels admin = new AdminPanels(ctx);
        historyPanel = admin.history();
        errorPanel = admin.errorsAndPending();
        logPanel = admin.logFile();
        changePanel = admin.changes();
        tabs.addTab("연동내역", historyPanel.component());
        tabs.addTab("변경내역", changePanel.component());
        tabs.addTab("오류/보류", errorPanel.component());
        tabs.addTab("로그", logPanel.component());
        tabs.addChangeListener(e -> refreshTab(tabs.getSelectedComponent()));
        add(tabs);

        loadSettings();
        refreshStatus();
        new javax.swing.Timer(1000, e -> refreshStatus()).start();   // 실행 시작/종료를 상태에 즉시 반영
        ctx.runner.addListener(r -> SwingUtilities.invokeLater(() -> onResult(r)));
    }

    private void refreshTab(Component c) {
        if (c == historyPanel.component()) historyPanel.refresh().run();
        else if (c == changePanel.component()) changePanel.refresh().run();
        else if (c == errorPanel.component()) errorPanel.refresh().run();
        else if (c == logPanel.component()) logPanel.refresh().run();
    }

    private JComponent statusTab() {
        JPanel p = new JPanel(new BorderLayout(8, 8));
        p.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        p.add(new JScrollPane(new JTable(statusModel)), BorderLayout.CENTER);
        JPanel b = new JPanel(new FlowLayout(FlowLayout.LEFT));
        JButton runDaily = new JButton("일배치 지금 실행");
        JButton runDailyFull = new JButton("일배치 전체실행");
        JButton runRt = new JButton("카드데이터연동 전체실행");
        JToggleButton pause = new JToggleButton("일시정지");
        runDaily.addActionListener(e -> ctx.scheduler.runNow(JobKind.MEMBER_DAILY));
        runDailyFull.setToolTipText("Y_MEMBER 전체를 처음부터 다시 읽어 연동합니다(이미 반영된 것은 무변경으로 건너뜁니다).");
        runDailyFull.addActionListener(e -> {
            if (JOptionPane.showConfirmDialog(this, "Y_MEMBER 전체를 처음부터 읽어 연동합니다.\n(이미 반영된 구성원은 무변경으로 건너뜁니다)\n계속할까요?", "일배치 전체실행", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION)
                ctx.scheduler.runFull(JobKind.MEMBER_DAILY);
        });
        runRt.setToolTipText("실시간 폴링을 잠시 멈추고 Y_MCARDTYPE 전체를 다시 연동한 뒤 폴링을 재개합니다.");
        runRt.addActionListener(e -> {
            if (JOptionPane.showConfirmDialog(this, "실시간 폴링을 잠시 멈추고 카드 테이블(Y_MCARDTYPE) 전체를 연동합니다.\n계속할까요?", "카드데이터연동 전체실행", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION)
                ctx.scheduler.runFull(JobKind.CARD_REALTIME);
        });
        pause.addActionListener(e -> { ctx.scheduler.setPaused(pause.isSelected()); refreshStatus(); });
        b.add(runDaily); b.add(runDailyFull); b.add(runRt); b.add(pause);
        p.add(b, BorderLayout.SOUTH);
        return p;
    }

    private JComponent settingsTab() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(3, 4, 3, 4);
        g.anchor = GridBagConstraints.WEST;
        int row = 0;
        row = line(p, g, row, "소스 DB 종류", srcType);
        row = line(p, g, row, "소스 HOST", srcHost);
        row = line(p, g, row, "소스 Port", srcPort);
        row = line(p, g, row, "소스 DB명(SID/서비스)", srcDb);
        row = line(p, g, row, "소스 계정", srcUser);
        row = line(p, g, row, "소스 비밀번호", pwRow(srcPw));
        JLabel tgtKind = new JLabel("MSSQL (고정 — ZTBMS 서버 DB)");
        tgtKind.setFont(tgtKind.getFont().deriveFont(Font.BOLD));
        row = line(p, g, row, "타깃 DB 종류", tgtKind);
        row = line(p, g, row, "타깃 HOST", tgtHost);
        row = line(p, g, row, "타깃 Port", tgtPort);
        row = line(p, g, row, "타깃 DB명", tgtDb);
        row = line(p, g, row, "타깃 계정", tgtUser);
        row = line(p, g, row, "타깃 비밀번호", pwRow(tgtPw));
        row = line(p, g, row, "드라이버 폴더", driverDir);
        row = line(p, g, row, "일배치 시각(HH:mm)", dailyTime);
        row = line(p, g, row, "실시간 폴링(초)", pollSec);
        g.gridx = 1; g.gridy = row++;
        p.add(dryRun, g);

        JPanel btn = new JPanel(new FlowLayout(FlowLayout.LEFT));
        JButton tSrc = new JButton("소스 접속 테스트");
        JButton tTgt = new JButton("타깃(MSSQL) 접속 테스트");
        srcType.addActionListener(e -> {
            // 종류를 바꿨을 때 포트가 이전 종류의 기본값이면 새 종류의 기본값으로 바꾼다.
            int cur = (Integer) srcPort.getValue();
            for (SourceDbType t : SourceDbType.values())
                if (cur == JdbcUrl.defaultPort(t)) { srcPort.setValue(JdbcUrl.defaultPort((SourceDbType) srcType.getSelectedItem())); break; }
        });
        JButton mk = new JButton("YS 테이블 생성");
        JButton save = new JButton("저장");
        tSrc.addActionListener(e -> testSource());
        tTgt.addActionListener(e -> testTarget());
        mk.addActionListener(e -> installSchema());
        save.addActionListener(e -> save());
        btn.add(tSrc); btn.add(tTgt); btn.add(mk); btn.add(save);
        g.gridx = 1; g.gridy = row++;
        p.add(btn, g);
        g.gridx = 1; g.gridy = row;
        p.add(settingMsg, g);
        return new JScrollPane(p);
    }

    private int line(JPanel p, GridBagConstraints g, int row, String label, JComponent c) {
        g.gridx = 0; g.gridy = row;
        p.add(new JLabel(label), g);
        g.gridx = 1;
        p.add(c, g);
        return row + 1;
    }

    /** 비밀번호 칸 + "표시" 체크박스. 체크하면 평문으로 보인다(유지보수 시 접속 정보 확인용). */
    private static JPanel pwRow(JPasswordField f) {
        char echo = f.getEchoChar();
        JCheckBox show = new JCheckBox("표시");
        show.addActionListener(e -> f.setEchoChar(show.isSelected() ? (char) 0 : echo));
        JPanel r = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        r.add(f); r.add(Box.createHorizontalStrut(6)); r.add(show);
        return r;
    }

    private String plain(String enc) {
        try { return enc == null || enc.isEmpty() ? "" : ctx.cipher.decrypt(enc); }
        catch (Exception e) { return ""; }
    }

    /** 저장된 URL을 HOST/Port/DB명으로 풀어 입력칸에 채운다(해석 불가하면 비움). */
    private static void fill(SourceDbType t, AppConfig.Db db, JTextField host, JSpinner port, JTextField name) {
        JdbcUrl.Parts p = JdbcUrl.parse(t, db.url);
        host.setText(p == null ? "" : p.host());
        port.setValue(p == null ? JdbcUrl.defaultPort(t) : p.port());
        name.setText(p == null ? "" : p.database());
    }

    private void loadSettings() {
        AppConfig c = ctx.config();
        srcType.setSelectedItem(c.sourceType);
        fill(c.sourceType, c.source, srcHost, srcPort, srcDb);
        srcUser.setText(c.source.user);
        fill(SourceDbType.MSSQL, c.target, tgtHost, tgtPort, tgtDb);
        tgtUser.setText(c.target.user);
        driverDir.setText(c.driverDir);
        dailyTime.setText(c.dailyTime);
        pollSec.setValue(c.pollSeconds);
        dryRun.setSelected(c.dryRun);
        srcPw.setText(plain(c.source.passwordEnc));
        tgtPw.setText(plain(c.target.passwordEnc));
    }

    /** 화면 입력으로 설정 사본을 만든다. 비밀번호 칸이 비면 기존 암호문을 유지. */
    private AppConfig collect() {
        AppConfig old = ctx.config();
        AppConfig c = new AppConfig();
        c.sourceType = (SourceDbType) srcType.getSelectedItem();
        c.source.url = JdbcUrl.build(c.sourceType, srcHost.getText(), (Integer) srcPort.getValue(), srcDb.getText());
        c.source.user = srcUser.getText().trim();
        c.source.driverClass = old.source.driverClass;
        c.source.passwordEnc = srcPw.getPassword().length == 0 ? old.source.passwordEnc
                : ctx.cipher.encrypt(new String(srcPw.getPassword()));
        c.target.url = JdbcUrl.build(SourceDbType.MSSQL, tgtHost.getText(), (Integer) tgtPort.getValue(), tgtDb.getText());
        c.target.user = tgtUser.getText().trim();
        c.target.passwordEnc = tgtPw.getPassword().length == 0 ? old.target.passwordEnc
                : ctx.cipher.encrypt(new String(tgtPw.getPassword()));
        c.driverDir = driverDir.getText().trim();
        c.dailyTime = dailyTime.getText().trim();
        c.pollSeconds = (Integer) pollSec.getValue();
        c.dryRun = dryRun.isSelected();
        c.retentionDays = old.retentionDays;
        c.groupCode = old.groupCode; c.companyCode = old.companyCode; c.companyName = old.companyName;
        c.memberKeyColumn = old.memberKeyColumn; c.batchSize = old.batchSize;
        return c;
    }

    private void save() {
        try {
            ctx.apply(collect());
            msg("저장했습니다. 스케줄을 다시 설정했습니다.", false);
        } catch (java.time.format.DateTimeParseException e) {
            msg("일배치 시각 형식 오류: HH:mm (예 02:00)", true);
        } catch (Exception e) {
            msg("저장 실패: " + e.getMessage(), true);
        }
    }

    private void testSource() {
        AppConfig c = collect();
        String cls = c.source.driverClass.isBlank() ? c.sourceType.defaultDriverClass() : c.source.driverClass;
        runTest("소스", () -> ctx.tester.test(ctx.driverDir(), cls, c.source, SourceDialect.of(c.sourceType).probeSql()));
    }

    private void testTarget() {
        AppConfig c = collect();
        runTest("타깃", () -> ctx.tester.test(ctx.driverDir(), SourceDbType.MSSQL.defaultDriverClass(), c.target, "SELECT 1"));
    }

    private void runTest(String name, java.util.function.Supplier<ConnectionTester.Result> job) {
        msg(name + " 접속 중...", false);
        new SwingWorker<ConnectionTester.Result, Void>() {
            protected ConnectionTester.Result doInBackground() { return job.get(); }
            protected void done() {
                try {
                    ConnectionTester.Result r = get();
                    msg(name + " [" + r.category() + "] " + r.message() + " (" + r.millis() + "ms)", !r.ok());
                } catch (Exception e) { msg(name + " 오류: " + e.getMessage(), true); }
            }
        }.execute();
    }

    private void installSchema() {
        AppConfig c = collect();
        new SwingWorker<Integer, Void>() {
            protected Integer doInBackground() throws Exception {
                try (Connection con = ctx.driverLoader.connect(ctx.driverDir(), SourceDbType.MSSQL.defaultDriverClass(),
                        c.target.url, c.target.user, ctx.cipher.decrypt(c.target.passwordEnc))) {
                    return SchemaInstaller.install(con);
                }
            }
            protected void done() {
                try { msg("YS 테이블 확인/생성 완료 (" + get() + "개 문장)", false); }
                catch (Exception e) { msg("YS 테이블 생성 실패: " + e.getMessage(), true); }
            }
        }.execute();
    }

    private void msg(String s, boolean error) {
        settingMsg.setForeground(error ? new Color(0xB00020) : new Color(0x1B5E20));
        settingMsg.setText(s);
    }

    private void onResult(JobResult r) {
        refreshStatus();
        if (isShowing()) {
            // 보이는 탭만 DB에서 다시 읽는다(작업 종료 시점에 맞춰 갱신)
            for (Component c : ((JTabbedPane) getContentPane().getComponent(0)).getComponents()) {
                if (c.isShowing()) refreshTab(c);
            }
        }
    }

    public void refreshStatus() {
        boolean fresh = statusModel.getRowCount() != JobKind.values().length;
        if (fresh) statusModel.setRowCount(0);
        int row = 0;
        for (JobKind k : JobKind.values()) {
            JobResult r = ctx.runner.lastResult(k);
            String state = ctx.runner.isRunning(k) ? "실행 중" : ctx.scheduler.isPaused() ? "일시정지" : "대기";
            Object[] v = {k.label(), state,
                    r == null ? "-" : r.finishedAt().format(TS),
                    r == null ? "" : r.read(), r == null ? "" : r.ok(), r == null ? "" : r.error(),
                    r == null ? "" : r.message()};
            if (fresh) statusModel.addRow(v);
            else for (int i = 0; i < v.length; i++)
                if (!java.util.Objects.equals(statusModel.getValueAt(row, i), v[i])) statusModel.setValueAt(v[i], row, i);
            row++;
        }
    }

    /** 트레이 툴팁용 한 줄 요약. */
    public String summary() {
        JobResult d = ctx.runner.lastResult(JobKind.MEMBER_DAILY);
        JobResult c = ctx.runner.lastResult(JobKind.CARD_REALTIME);
        return "일배치: " + (d == null ? "-" : d.success() ? "정상" : "오류")
                + " / 실시간: " + (c == null ? "-" : c.success() ? "정상" : "오류");
    }
}
