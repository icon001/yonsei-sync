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
import java.util.EnumMap;
import java.util.Map;

/** 메인 화면: 왼쪽 메뉴로 현황 / 환경설정 / 연동내역 / 변경내역 / 오류·보류 / 로그를 전환한다. */
public final class MainFrame extends JFrame {
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AppContext ctx;
    private final DefaultTableModel statusModel = new DefaultTableModel(
            new String[]{"작업", "상태", "마지막 실행", "읽음", "성공", "오류", "건너뜀", "메시지"}, 0) {
        public boolean isCellEditable(int r, int c) { return false; }
    };
    private AdminPanels.Panel historyPanel, changePanel, errorPanel, logPanel;
    private final CardLayout pages = new CardLayout();
    private final JPanel content = new JPanel(pages);
    private final JLabel pageTitle = new JLabel();
    private final JLabel pageSub = Ui.sub(" ");
    private JComponent currentPage;
    private final Map<JobKind, StatCard> statCards = new EnumMap<>(JobKind.class);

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
        for (JSpinner sp : new JSpinner[]{srcPort, tgtPort, pollSec})
            sp.setEditor(new JSpinner.NumberEditor(sp, "#"));   // 천 단위 구분 기호 없이 1433으로 표시
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new java.awt.event.WindowAdapter() {   // X = 종료가 아니라 트레이로 숨김(종료는 트레이 메뉴)
            @Override public void windowClosing(java.awt.event.WindowEvent e) { setVisible(false); }
        });
        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        setSize(Math.min(1180, screen.width), Math.min(780, screen.height));
        setMinimumSize(new Dimension(Math.min(1000, screen.width), Math.min(620, screen.height)));
        setLocationRelativeTo(null);

        AdminPanels admin = new AdminPanels(ctx);
        historyPanel = admin.history();
        errorPanel = admin.errorsAndPending();
        logPanel = admin.logFile();
        changePanel = admin.changes();

        JPanel side = new JPanel();
        side.setLayout(new BoxLayout(side, BoxLayout.Y_AXIS));
        side.setBackground(Ui.SIDE);
        side.setBorder(BorderFactory.createEmptyBorder(22, 14, 16, 14));
        side.setPreferredSize(new Dimension(200, 0));
        side.add(sideText("연세대학교", Ui.SIDE_SUB, Font.PLAIN, 12f));
        side.add(sideText("모바일 학생증 연동", Color.WHITE, Font.BOLD, 16f));
        side.add(Box.createVerticalStrut(22));
        ButtonGroup group = new ButtonGroup();
        addPage(side, group, "현황", "작업 상태를 확인하고 실행합니다", statusTab(), null);
        addPage(side, group, "환경설정", "DB 접속과 실행 주기를 설정합니다", settingsTab(), null);
        addPage(side, group, "연동내역", "작업별 실행 결과", historyPanel.component(), historyPanel.refresh());
        addPage(side, group, "변경내역", "타깃에 반영된 변경", changePanel.component(), changePanel.refresh());
        addPage(side, group, "오류/보류", "처리하지 못한 항목", errorPanel.component(), errorPanel.refresh());
        addPage(side, group, "로그", "일자별 로그 파일", logPanel.component(), logPanel.refresh());
        side.add(Box.createVerticalGlue());
        side.add(sideText("<html>창을 닫아도 트레이에서<br>계속 실행됩니다</html>", Ui.SIDE_SUB, Font.PLAIN, 12f));

        pageTitle.setFont(pageTitle.getFont().deriveFont(Font.BOLD, 22f));
        JPanel head = new JPanel(new GridLayout(0, 1, 0, 2));
        head.setOpaque(false);
        head.add(pageTitle);
        head.add(pageSub);
        content.setOpaque(false);
        JPanel main = new JPanel(new BorderLayout(0, 16));
        main.setBackground(Ui.GROUND);
        main.setBorder(BorderFactory.createEmptyBorder(20, 24, 20, 24));
        main.add(head, BorderLayout.NORTH);
        main.add(content, BorderLayout.CENTER);

        add(side, BorderLayout.WEST);
        add(main, BorderLayout.CENTER);

        loadSettings();
        refreshStatus();
        new javax.swing.Timer(1000, e -> refreshStatus()).start();   // 실행 시작/종료를 상태에 즉시 반영
        ctx.runner.addListener(r -> SwingUtilities.invokeLater(() -> onResult(r)));
    }

    private static JLabel sideText(String text, Color color, int style, float size) {
        JLabel l = new JLabel(text);
        l.setForeground(color);
        l.setFont(l.getFont().deriveFont(style, size));
        l.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 0));
        l.setAlignmentX(LEFT_ALIGNMENT);
        return l;
    }

    private final Map<JComponent, Runnable> refreshers = new java.util.HashMap<>();

    /** 왼쪽 메뉴 항목과 본문 화면을 함께 등록한다. 첫 항목이 처음 화면이 된다. */
    private void addPage(JPanel side, ButtonGroup group, String title, String subtitle, JComponent page, Runnable refresh) {
        Ui.NavButton b = new Ui.NavButton(title);
        if (refresh != null) refreshers.put(page, refresh);
        content.add(page, title);
        Runnable open = () -> {
            currentPage = page;
            pages.show(content, title);
            pageTitle.setText(title);
            pageSub.setText(subtitle);
        };
        b.addActionListener(e -> { open.run(); refreshPage(); });
        group.add(b);
        side.add(b);
        side.add(Box.createVerticalStrut(4));
        if (group.getButtonCount() == 1) { b.setSelected(true); open.run(); }
    }

    private void refreshPage() {
        Runnable r = refreshers.get(currentPage);
        if (r != null) r.run();
    }

    /** 현황의 작업별 요약 카드. */
    private static final class StatCard extends Ui.Card {
        private final Ui.Chip state = new Ui.Chip();
        private final JLabel read = number(Ui.INK), ok = number(Ui.OK), error = number(Ui.ERR), skipped = number(Ui.SUB);
        private final JLabel last = Ui.sub(" ");

        StatCard(String title) {
            super(new BorderLayout(0, 12));
            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            head.add(Ui.heading(title), BorderLayout.WEST);
            head.add(state, BorderLayout.EAST);
            JPanel nums = new JPanel(new GridLayout(1, 4, 8, 0));
            nums.setOpaque(false);
            nums.add(cell("읽음", read));
            nums.add(cell("성공", ok));
            nums.add(cell("오류", error));
            nums.add(cell("건너뜀", skipped));
            add(head, BorderLayout.NORTH);
            add(nums, BorderLayout.CENTER);
            add(last, BorderLayout.SOUTH);
        }

        private static JLabel number(Color c) {
            JLabel l = new JLabel("-");
            l.setForeground(c);
            l.setFont(l.getFont().deriveFont(Font.BOLD, 24f));
            return l;
        }

        private static JPanel cell(String name, JLabel value) {
            JPanel p = new JPanel(new BorderLayout());
            p.setOpaque(false);
            p.add(Ui.sub(name), BorderLayout.NORTH);
            p.add(value, BorderLayout.CENTER);
            return p;
        }

        void update(String stateText, JobResult r) {
            state.show(stateText, stateTone(stateText));
            read.setText(r == null ? "-" : String.format("%,d", (long) r.read()));
            ok.setText(r == null ? "-" : String.format("%,d", (long) r.ok()));
            error.setText(r == null ? "-" : String.format("%,d", (long) r.error()));
            skipped.setText(r == null ? "-" : String.format("%,d", (long) r.skipped()));
            String text = r == null ? "아직 실행한 적이 없습니다" : "마지막 실행 " + r.finishedAt().format(TS) + " · " + r.message();
            last.setText(text);
            last.setToolTipText(text);
        }
    }

    private static Ui.Tone stateTone(String s) {
        return s.equals("실행 중") ? Ui.Tone.OK : s.equals("일시정지") ? Ui.Tone.WARN : Ui.Tone.OFF;
    }

    private JComponent statusTab() {
        JPanel cards = new JPanel(new GridLayout(1, 0, 14, 0));
        cards.setOpaque(false);
        for (JobKind k : JobKind.values()) {
            StatCard c = new StatCard(k.label());
            statCards.put(k, c);
            cards.add(c);
        }
        JTable table = new JTable(statusModel);
        Ui.style(table);
        Ui.chipColumn(table, "상태", v -> v, MainFrame::stateTone);
        int[] widths = {180, 80, 140, 56, 56, 56, 64, 200};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        table.getColumnModel().getColumn(0).setMinWidth(175);   // 작업 이름이 잘리지 않게
        table.getColumnModel().getColumn(2).setMinWidth(145);   // 마지막 실행 시각
        table.getColumnModel().getColumn(1).setMinWidth(76);    // 상태 표시
        Ui.Card tableCard = new Ui.Card(new BorderLayout());
        tableCard.add(Ui.scroll(table), BorderLayout.CENTER);
        JButton runDaily = Ui.primary("일배치 지금 실행");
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
        Ui.Card actions = new Ui.Card(new BorderLayout(0, 12));
        actions.add(Ui.heading("작업 실행"), BorderLayout.NORTH);
        actions.add(Ui.bar(runDaily, runDailyFull, runRt, pause), BorderLayout.CENTER);

        JPanel top = new JPanel(new BorderLayout(0, 14));
        top.setOpaque(false);
        top.add(cards, BorderLayout.NORTH);
        top.add(actions, BorderLayout.SOUTH);
        JPanel p = new JPanel(new BorderLayout(0, 14));
        p.setOpaque(false);
        p.add(top, BorderLayout.NORTH);
        p.add(tableCard, BorderLayout.CENTER);
        return p;
    }

    private JComponent settingsTab() {
        JPanel src = form();
        int row = 0;
        row = line(src, row, "DB 종류", srcType);
        row = line(src, row, "HOST", srcHost);
        row = line(src, row, "Port", srcPort);
        row = line(src, row, "DB명(SID/서비스)", srcDb);
        row = line(src, row, "계정", srcUser);
        line(src, row, "비밀번호", pwRow(srcPw));

        JPanel tgt = form();
        row = 0;
        JLabel tgtKind = new JLabel("MSSQL (고정 — ZTBMS 서버 DB)");
        tgtKind.setFont(tgtKind.getFont().deriveFont(Font.BOLD));
        row = line(tgt, row, "DB 종류", tgtKind);
        row = line(tgt, row, "HOST", tgtHost);
        row = line(tgt, row, "Port", tgtPort);
        row = line(tgt, row, "DB명", tgtDb);
        row = line(tgt, row, "계정", tgtUser);
        line(tgt, row, "비밀번호", pwRow(tgtPw));

        JPanel run = form();
        row = 0;
        row = line(run, row, "드라이버 폴더", driverDir);
        row = line(run, row, "일배치 시각(HH:mm)", dailyTime);
        row = line(run, row, "실시간 폴링(초)", pollSec);
        dryRun.setOpaque(false);
        line(run, row, "시험 모드", dryRun);

        JButton tSrc = new JButton("소스 접속 테스트");
        JButton tTgt = new JButton("타깃(MSSQL) 접속 테스트");
        srcType.addActionListener(e -> {
            // 종류를 바꿨을 때 포트가 이전 종류의 기본값이면 새 종류의 기본값으로 바꾼다.
            int cur = (Integer) srcPort.getValue();
            for (SourceDbType t : SourceDbType.values())
                if (cur == JdbcUrl.defaultPort(t)) { srcPort.setValue(JdbcUrl.defaultPort((SourceDbType) srcType.getSelectedItem())); break; }
        });
        JButton mk = new JButton("YS 테이블 생성");
        JButton save = Ui.primary("저장");
        tSrc.addActionListener(e -> testSource());
        tTgt.addActionListener(e -> testTarget());
        mk.addActionListener(e -> installSchema());
        save.addActionListener(e -> save());

        JPanel dbs = new JPanel(new GridLayout(1, 2, 14, 0));
        dbs.setOpaque(false);
        dbs.add(section("소스 DB", src, Ui.bar(tSrc)));
        dbs.add(section("타깃 DB", tgt, Ui.bar(tTgt, mk)));

        // 저장 버튼과 결과 메시지는 스크롤해도 보이도록 아래에 고정한다.
        Ui.Card foot = new Ui.Card(new BorderLayout(14, 0));
        foot.setBorder(BorderFactory.createEmptyBorder(10, 18, 10, 12));
        foot.add(settingMsg, BorderLayout.CENTER);
        foot.add(save, BorderLayout.EAST);

        JPanel body = new WidthTrackingPanel();
        body.setLayout(new BorderLayout(0, 14));
        body.setOpaque(false);
        body.add(dbs, BorderLayout.NORTH);
        body.add(section("실행 설정", run, null), BorderLayout.SOUTH);
        JScrollPane scroll = new JScrollPane(body);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(16);

        JPanel p = new JPanel(new BorderLayout(0, 14));
        p.setOpaque(false);
        p.add(scroll, BorderLayout.CENTER);
        p.add(foot, BorderLayout.SOUTH);
        return p;
    }

    /** 스크롤 영역 안에서 폭을 창에 맞춘다(가로 스크롤 방지). */
    private static final class WidthTrackingPanel extends JPanel implements Scrollable {
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return Math.max(16, r.height - 16); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    private static JPanel form() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setOpaque(false);
        return p;
    }

    private static Ui.Card section(String title, JComponent form, JComponent buttons) {
        Ui.Card c = new Ui.Card(new BorderLayout(0, 12));
        c.add(Ui.heading(title), BorderLayout.NORTH);
        c.add(form, BorderLayout.CENTER);
        if (buttons != null) c.add(buttons, BorderLayout.SOUTH);
        return c;
    }

    private int line(JPanel p, int row, String label, JComponent c) {
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(4, 0, 4, 12);
        g.anchor = GridBagConstraints.WEST;
        g.gridx = 0; g.gridy = row;
        JLabel l = Ui.bold(label);
        l.setLabelFor(c);
        p.add(l, g);
        g.gridx = 1;
        g.weightx = 1;
        g.fill = GridBagConstraints.HORIZONTAL;
        g.insets = new Insets(4, 0, 4, 0);
        p.add(c, g);
        return row + 1;
    }

    /** 비밀번호 칸 + "표시" 체크박스. 체크하면 평문으로 보인다(유지보수 시 접속 정보 확인용). */
    private static JPanel pwRow(JPasswordField f) {
        char echo = f.getEchoChar();
        JCheckBox show = new JCheckBox("표시");
        show.addActionListener(e -> f.setEchoChar(show.isSelected() ? (char) 0 : echo));
        show.setOpaque(false);
        JPanel r = new JPanel(new BorderLayout(8, 0));
        r.setOpaque(false);
        r.add(f, BorderLayout.CENTER);
        r.add(show, BorderLayout.EAST);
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
        settingMsg.setForeground(error ? Ui.ERR : Ui.OK);
        settingMsg.setText(s);
        settingMsg.setToolTipText(s);
    }

    private void onResult(JobResult r) {
        refreshStatus();
        if (isShowing()) refreshPage();   // 보이는 화면만 DB에서 다시 읽는다(작업 종료 시점에 맞춰 갱신)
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
                    r == null ? "" : r.skipped(), r == null ? "" : r.message()};
            statCards.get(k).update(state, r);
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
