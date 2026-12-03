package kr.co.rotex.ysync.app;

import kr.co.rotex.ysync.core.JobKind;
import kr.co.rotex.ysync.infra.AdminRepo;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableColumnModel;
import java.awt.*;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** 연동내역 / 오류·보류 / 로그 탭. DB 조회는 백그라운드로 하고, 탭이 보일 때와 작업이 끝날 때 새로 고친다. */
final class AdminPanels {
    /** 화면 컴포넌트와 새로 고침 동작. */
    record Panel(JComponent component, Runnable refresh) { }

    private interface DbWork<T> { T run(Connection c) throws Exception; }

    private static final int LOG_TAIL_BYTES = 256 * 1024;

    private final AppContext ctx;

    AdminPanels(AppContext ctx) { this.ctx = ctx; }

    // ------------------------------------------------------------------ 연동내역

    Panel history() {
        DefaultTableModel model = model(AdminRepo.LOG_COLUMNS);
        JTable table = table(model, 60, 140, 90, 50, 50, 50, 60, 40, 400);
        JComboBox<String> job = new JComboBox<>(new String[]{"전체", JobKind.MEMBER_DAILY.label(), JobKind.CARD_REALTIME.label()});
        JSpinner limit = new JSpinner(new SpinnerNumberModel(200, 10, 5000, 50));
        JLabel status = new JLabel(" ");
        JButton reload = new JButton("새로고침");

        Runnable refresh = () -> {
            String name = job.getSelectedIndex() == 1 ? JobKind.MEMBER_DAILY.name()
                    : job.getSelectedIndex() == 2 ? JobKind.CARD_REALTIME.name() : null;
            int n = (Integer) limit.getValue();
            async(c -> AdminRepo.logs(c, name, n), rows -> {
                fill(model, rows);
                status.setForeground(UIManager.getColor("Label.foreground"));
                status.setText(rows.size() + "건");
            }, e -> fail(status, e));
        };
        reload.addActionListener(e -> refresh.run());
        job.addActionListener(e -> refresh.run());

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        top.add(new JLabel("작업")); top.add(job);
        top.add(new JLabel("최근")); top.add(limit);
        top.add(reload); top.add(status);
        return new Panel(wrap(top, new JScrollPane(table)), refresh);
    }

    // ------------------------------------------------------------------ 변경내역

    Panel changes() {
        DefaultTableModel model = model(AdminRepo.CHANGE_COLUMNS);
        JTable table = table(model, 60, 140, 90, 100, 80, 70, 600);
        JComboBox<String> job = new JComboBox<>(new String[]{"전체", JobKind.MEMBER_DAILY.label(), JobKind.CARD_REALTIME.label()});
        JTextField key = new JTextField(10);
        JSpinner limit = new JSpinner(new SpinnerNumberModel(500, 10, 5000, 100));
        JLabel status = new JLabel(" ");
        JButton reload = new JButton("조회");

        Runnable refresh = () -> {
            String name = job.getSelectedIndex() == 1 ? JobKind.MEMBER_DAILY.name()
                    : job.getSelectedIndex() == 2 ? JobKind.CARD_REALTIME.name() : null;
            String k = key.getText();
            int n = (Integer) limit.getValue();
            async(c -> AdminRepo.changes(c, name, k, n), rows -> {
                fill(model, rows);
                status.setForeground(UIManager.getColor("Label.foreground"));
                status.setText(rows.size() + "건");
            }, e -> fail(status, e));
        };
        reload.addActionListener(e -> refresh.run());
        key.addActionListener(e -> refresh.run());
        job.addActionListener(e -> refresh.run());

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        top.add(new JLabel("작업")); top.add(job);
        top.add(new JLabel("사번/학번")); top.add(key);
        top.add(new JLabel("최근")); top.add(limit);
        top.add(reload); top.add(status);
        return new Panel(wrap(top, new JScrollPane(table)), refresh);
    }

    // ------------------------------------------------------------------ 오류 / 보류

    Panel errorsAndPending() {
        DefaultTableModel errModel = model(AdminRepo.ERROR_COLUMNS);
        DefaultTableModel pendModel = model(AdminRepo.PENDING_COLUMNS);
        JTable errTable = table(errModel, 60, 140, 90, 110, 130, 400);
        JTable pendTable = table(pendModel, 60, 140, 100, 60, 110, 60, 400);
        JLabel status = new JLabel(" ");

        Runnable refresh = () -> async(c -> new List[]{AdminRepo.errors(c, 1000), AdminRepo.pending(c, 1000)}, r -> {
            @SuppressWarnings("unchecked") List<Object[]> e = r[0];
            @SuppressWarnings("unchecked") List<Object[]> p = r[1];
            fill(errModel, e);
            fill(pendModel, p);
            status.setForeground(UIManager.getColor("Label.foreground"));
            status.setText("오류 " + e.size() + "건 / 보류 " + p.size() + "건");
        }, e -> fail(status, e));

        JButton reload = new JButton("새로고침");
        JButton delErr = new JButton("선택 오류 삭제");
        JButton clrErr = new JButton("오류 모두 삭제");
        JButton delPend = new JButton("선택 보류 삭제");
        JButton retry = new JButton("카드데이터연동 전체실행(보류 재처리)");
        reload.addActionListener(e -> refresh.run());
        retry.addActionListener(e -> { ctx.scheduler.runFull(JobKind.CARD_REALTIME); status.setText("전체실행을 요청했습니다. 결과는 곧 반영됩니다."); });
        delErr.addActionListener(e -> {
            List<Long> ids = selectedIds(errTable);
            if (ids.isEmpty()) { status.setText("삭제할 오류를 선택하세요."); return; }
            if (!confirm("선택한 오류 " + ids.size() + "건을 목록에서 삭제합니다.\n(원본 데이터나 카드 정보는 바뀌지 않습니다)")) return;
            async(c -> AdminRepo.deleteErrors(c, ids), n -> { status.setText(n + "건 삭제"); refresh.run(); }, ex -> fail(status, ex));
        });
        clrErr.addActionListener(e -> {
            if (!confirm("오류 목록을 모두 삭제합니다.")) return;
            async(AdminRepo::clearErrors, n -> { status.setText(n + "건 삭제"); refresh.run(); }, ex -> fail(status, ex));
        });
        delPend.addActionListener(e -> {
            List<Long> ids = selectedIds(pendTable);
            if (ids.isEmpty()) { status.setText("삭제할 보류를 선택하세요."); return; }
            if (!confirm("선택한 보류 " + ids.size() + "건을 삭제합니다.\n삭제하면 해당 카드는 소스가 다시 변경될 때까지 반영되지 않습니다.")) return;
            async(c -> AdminRepo.deletePending(c, ids), n -> { status.setText(n + "건 삭제"); refresh.run(); }, ex -> fail(status, ex));
        });

        JPanel errBar = new JPanel(new FlowLayout(FlowLayout.LEFT));
        errBar.add(new JLabel("오류")); errBar.add(delErr); errBar.add(clrErr);
        JPanel pendBar = new JPanel(new FlowLayout(FlowLayout.LEFT));
        pendBar.add(new JLabel("보류")); pendBar.add(delPend); pendBar.add(retry);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                wrap(errBar, new JScrollPane(errTable)), wrap(pendBar, new JScrollPane(pendTable)));
        split.setResizeWeight(0.5);

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        top.add(reload); top.add(status);
        return new Panel(wrap(top, split), refresh);
    }

    // ------------------------------------------------------------------ 로그 파일

    Panel logFile() {
        JTextArea area = new JTextArea();
        area.setEditable(false);
        area.setFocusable(true);
        area.setDragEnabled(false);
        area.getCaret().setSelectionVisible(true);   // 포커스를 잃어도 선택 표시 유지
        area.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mousePressed(java.awt.event.MouseEvent e) { area.requestFocusInWindow(); }
        });
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JComboBox<String> level = new JComboBox<>(new String[]{"전체", "경고 이상", "오류만"});
        JCheckBox follow = new JCheckBox("끝으로 이동", true);
        JLabel status = new JLabel(" ");
        JButton reload = new JButton("새로고침");
        JButton copy = new JButton("복사");
        JComboBox<String> files = new JComboBox<>();
        area.setSelectionColor(new Color(0x3875D7));
        area.setSelectedTextColor(Color.WHITE);
        area.getCaret().setVisible(true);
        // 마우스로 선택 후 Ctrl+C 또는 오른쪽 클릭 메뉴/복사 버튼. 선택이 없으면 전체를 복사한다.
        Runnable doCopy = () -> {
            String t = area.getSelectedText();
            if (t == null || t.isEmpty()) t = area.getText();
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(t), null);
            status.setText("복사했습니다 (" + t.length() + "자)");
        };
        copy.addActionListener(e -> doCopy.run());
        JPopupMenu pop = new JPopupMenu();
        JMenuItem miCopy = new JMenuItem("복사");
        miCopy.addActionListener(e -> doCopy.run());
        JMenuItem miAll = new JMenuItem("전체 선택");
        miAll.addActionListener(e -> { area.requestFocusInWindow(); area.selectAll(); });
        pop.add(miCopy); pop.add(miAll);
        area.setComponentPopupMenu(pop);

        boolean[] loading = {false};
        Runnable loadFiles = () -> {
            Path dir = ctx.home.resolve("logs");
            List<String> names = new ArrayList<>();
            try (java.util.stream.Stream<Path> st = Files.list(dir)) {
                st.map(f -> f.getFileName().toString()).filter(n -> n.matches("ysync\\d{8}\\.log")).forEach(names::add);
            } catch (IOException ignore) { }
            names.sort(java.util.Comparator.reverseOrder());
            Object sel = files.getSelectedItem();
            loading[0] = true;
            files.removeAllItems();
            for (String n : names) files.addItem(n);
            if (sel != null && names.contains(sel.toString())) files.setSelectedItem(sel);
            else if (!names.isEmpty()) files.setSelectedIndex(0);   // 가장 최근 파일
            loading[0] = false;
        };

        Runnable refresh = () -> {
            int idx = level.getSelectedIndex();
            loadFiles.run();
            Path file = files.getSelectedItem() == null
                    ? ctx.home.resolve("logs").resolve("ysync" + java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE) + ".log")
                    : ctx.home.resolve("logs").resolve(files.getSelectedItem().toString());
            new SwingWorker<String, Void>() {
                protected String doInBackground() throws IOException { return filter(tail(file), idx); }
                protected void done() {
                    try {
                        String text = get();
                        if (!text.equals(area.getText())) {   // 내용이 같으면 그대로 두어 선택이 풀리지 않게 한다
                            area.setText(text);
                            if (follow.isSelected()) area.setCaretPosition(area.getDocument().getLength());
                            else area.setCaretPosition(0);
                        }
                        status.setText(file + (Files.exists(file) ? "" : " (아직 없음)"));
                    } catch (Exception e) { status.setText("로그를 읽지 못했습니다: " + rootMessage(e)); }
                }
            }.execute();
        };
        reload.addActionListener(e -> refresh.run());
        level.addActionListener(e -> refresh.run());
        files.addActionListener(e -> { if (!loading[0]) refresh.run(); });

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        top.add(new JLabel("파일")); top.add(files);
        top.add(new JLabel("수준")); top.add(level); top.add(follow); top.add(reload); top.add(copy); top.add(status);
        return new Panel(wrap(top, new JScrollPane(area)), refresh);
    }

    /** logs 폴더에서 ysyncYYYYMMDD.log 중 가장 최근 파일. 없으면 fallback. */
    static Path latestLog(Path dir, Path fallback) {
        try (java.util.stream.Stream<Path> st = Files.list(dir)) {
            return st.filter(f -> f.getFileName().toString().matches("ysync\\d{8}\\.log"))
                    .max(java.util.Comparator.comparing(f -> f.getFileName().toString())).orElse(fallback);
        } catch (IOException e) { return fallback; }
    }

    /** 파일 끝 일부만 읽는다(큰 로그를 통째로 올리지 않음). 잘린 첫 줄은 버린다. */
    static String tail(Path file) throws IOException {
        if (!Files.exists(file)) return "";
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
            long len = f.length();
            long start = Math.max(0, len - LOG_TAIL_BYTES);
            byte[] buf = new byte[(int) (len - start)];
            f.seek(start);
            f.readFully(buf);
            String s = new String(buf, StandardCharsets.UTF_8);
            if (start > 0) { int nl = s.indexOf('\n'); if (nl >= 0) s = s.substring(nl + 1); }
            return s;
        }
    }

    /** 수준 필터. 스택 트레이스 등 시각으로 시작하지 않는 줄은 앞 줄을 따라간다. */
    static String filter(String text, int level) {
        if (level == 0 || text.isEmpty()) return text;
        StringBuilder sb = new StringBuilder();
        boolean keep = false;
        for (String line : text.split("\n", -1)) {
            boolean stamped = line.length() > 23 && Character.isDigit(line.charAt(0)) && line.charAt(4) == '-';
            if (stamped) {
                keep = line.contains(" ERROR ") || (level == 1 && line.contains(" WARN "));
            }
            if (keep) sb.append(line).append('\n');
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ 공통

    private <T> void async(DbWork<T> work, Consumer<T> ok, Consumer<Exception> err) {
        new SwingWorker<T, Void>() {
            protected T doInBackground() throws Exception {
                try (Connection c = ctx.connector.openTarget(ctx.config())) { return work.run(c); }
            }
            protected void done() {
                try { ok.accept(get()); }
                catch (Exception e) { err.accept(e); }
            }
        }.execute();
    }

    private static void fail(JLabel status, Exception e) {
        status.setForeground(new Color(0xB00020));
        status.setText("조회 실패: " + rootMessage(e));
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) t = t.getCause();
        String m = t.getMessage();
        return m == null ? t.getClass().getSimpleName() : m;
    }

    private boolean confirm(String text) {
        return JOptionPane.showConfirmDialog(null, text, "확인", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION;
    }

    private static List<Long> selectedIds(JTable t) {
        List<Long> ids = new ArrayList<>();
        for (int viewRow : t.getSelectedRows()) {
            Object v = t.getValueAt(viewRow, 0);
            if (v instanceof Number n) ids.add(n.longValue());
        }
        return ids;
    }

    private static DefaultTableModel model(String[] cols) {
        return new DefaultTableModel(cols, 0) {
            public boolean isCellEditable(int r, int c) { return false; }
        };
    }

    private static void fill(DefaultTableModel m, List<Object[]> rows) {
        m.setRowCount(0);
        for (Object[] r : rows) m.addRow(r);
    }

    private static JTable table(DefaultTableModel m, int... widths) {
        JTable t = new JTable(m);
        t.setAutoCreateRowSorter(true);
        t.setAutoResizeMode(JTable.AUTO_RESIZE_LAST_COLUMN);
        t.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        JPopupMenu pop = new JPopupMenu();   // 선택한 행 복사(Ctrl+C와 같음, 탭으로 구분)
        JMenuItem copy = new JMenuItem("복사");
        copy.addActionListener(e -> t.getActionMap().get("copy").actionPerformed(
                new java.awt.event.ActionEvent(t, java.awt.event.ActionEvent.ACTION_PERFORMED, "copy")));
        JMenuItem all = new JMenuItem("전체 선택");
        all.addActionListener(e -> t.selectAll());
        pop.add(copy); pop.add(all);
        t.setComponentPopupMenu(pop);
        TableColumnModel cm = t.getColumnModel();
        for (int i = 0; i < widths.length && i < cm.getColumnCount(); i++) cm.getColumn(i).setPreferredWidth(widths[i]);
        return t;
    }

    private static JPanel wrap(JComponent top, JComponent center) {
        JPanel p = new JPanel(new BorderLayout(4, 4));
        p.add(top, BorderLayout.NORTH);
        p.add(center, BorderLayout.CENTER);
        return p;
    }
}
