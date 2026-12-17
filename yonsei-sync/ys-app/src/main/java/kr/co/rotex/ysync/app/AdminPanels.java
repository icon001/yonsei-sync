package kr.co.rotex.ysync.app;

import kr.co.rotex.ysync.core.JobKind;
import kr.co.rotex.ysync.infra.AdminRepo;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableColumnModel;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultStyledDocument;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.*;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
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
        JTable table = table(model, 60, 140, 90, 64, 64, 56, 60, 44, 400);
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

        Ui.chipColumn(table, "작업", Ui::jobLabel, Ui::jobTone);
        JPanel top = Ui.bar(Ui.bold("작업"), job, Ui.bold("최근"), limit, reload, status);
        return new Panel(card(top, Ui.scroll(table)), refresh);
    }

    // ------------------------------------------------------------------ 변경내역

    Panel changes() {
        DefaultTableModel model = model(AdminRepo.CHANGE_COLUMNS);
        JTable table = table(model, 60, 140, 80, 100, 80, 100, 600);
        JComboBox<String> job = new JComboBox<>(new String[]{"전체", JobKind.MEMBER_DAILY.label(), JobKind.CARD_REALTIME.label()});
        JTextField key = new JTextField(10);
        JSpinner limit = new JSpinner(new SpinnerNumberModel(500, 10, 5000, 100));
        JLabel status = new JLabel(" ");
        JButton reload = Ui.primary("조회");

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

        Ui.chipColumn(table, "작업", Ui::jobLabel, Ui::jobTone);
        Ui.chipColumn(table, "구분", v -> v, v -> switch (v) {
            case "INSERT" -> Ui.Tone.OK;
            case "DELETE" -> Ui.Tone.ERR;
            case "PENDING" -> Ui.Tone.WARN;
            default -> Ui.Tone.INFO;
        });
        key.putClientProperty("JTextField.placeholderText", "전체");
        JPanel top = Ui.bar(Ui.bold("작업"), job, Ui.bold("사번/학번"), key, Ui.bold("최근"), limit, reload, status);
        return new Panel(card(top, Ui.scroll(table)), refresh);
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
        JButton delErr = Ui.danger("선택 오류 삭제");
        JButton clrErr = Ui.danger("오류 모두 삭제");
        JButton delPend = Ui.danger("선택 보류 삭제");
        JButton retry = Ui.primary("카드데이터연동 전체실행(보류 재처리)");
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

        Ui.chipColumn(errTable, "작업", Ui::jobLabel, Ui::jobTone);
        Ui.chipColumn(errTable, "오류 코드", v -> v, v -> Ui.Tone.ERR);
        JPanel errBar = Ui.bar(Ui.heading("오류"), delErr, clrErr);
        JPanel pendBar = Ui.bar(Ui.heading("보류"), delPend, retry);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                card(errBar, Ui.scroll(errTable)), card(pendBar, Ui.scroll(pendTable)));
        split.setResizeWeight(0.5);
        split.setDividerSize(12);
        split.setBorder(BorderFactory.createEmptyBorder());
        split.setOpaque(false);

        JPanel p = new JPanel(new BorderLayout(0, 12));
        p.setOpaque(false);
        p.add(Ui.bar(reload, status), BorderLayout.NORTH);
        p.add(split, BorderLayout.CENTER);
        return new Panel(p, refresh);
    }

    // ------------------------------------------------------------------ 로그 파일

    Panel logFile() {
        JTextPane area = new JTextPane() {   // 긴 줄은 접지 않고 가로 스크롤
            @Override public boolean getScrollableTracksViewportWidth() {
                return getUI().getPreferredSize(this).width <= getParent().getWidth();
            }
        };
        area.setEditable(false);
        area.setFocusable(true);
        area.setDragEnabled(false);
        area.getCaret().setSelectionVisible(true);   // 포커스를 잃어도 선택 표시 유지
        area.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mousePressed(java.awt.event.MouseEvent e) { area.requestFocusInWindow(); }
        });
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        area.setBackground(new Color(0x0F172A));
        area.setForeground(LOG_TEXT);
        area.setCaretColor(LOG_TEXT);
        area.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        JComboBox<String> level = new JComboBox<>(new String[]{"전체", "경고 이상", "오류만"});
        JCheckBox follow = new JCheckBox("끝으로 이동", true);
        JLabel status = new JLabel(" ");
        JButton reload = new JButton("새로고침");
        JButton copy = new JButton("복사");
        JComboBox<String> files = new JComboBox<>();
        JTextField query = new JTextField(20);
        query.putClientProperty("JTextField.placeholderText", "사번 또는 카드번호");
        query.putClientProperty("JTextField.showClearButton", true);
        JCheckBox allDays = new JCheckBox("모든 날짜에서 찾기", true);
        JButton find = Ui.primary("검색");
        area.setSelectionColor(new Color(0x3875D7));
        area.setSelectedTextColor(Color.WHITE);
        area.getCaret().setVisible(true);
        // 마우스로 선택 후 Ctrl+C 또는 오른쪽 클릭 메뉴/복사 버튼. 선택이 없으면 전체를 복사한다.
        Runnable doCopy = () -> {
            String t = area.getSelectedText();
            if (t == null || t.isEmpty()) t = plainText(area);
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

        int[] seq = {0};           // 늦게 끝난 이전 검색이 화면을 덮지 않게 한다
        String[] shown = {""};     // 지금 화면에 강조한 검색어
        Runnable refresh = () -> {
            int idx = level.getSelectedIndex();
            String term = query.getText().trim();
            loadFiles.run();
            files.setEnabled(term.isEmpty() || !allDays.isSelected());
            Path logs = ctx.home.resolve("logs");
            Path file = files.getSelectedItem() == null
                    ? logs.resolve("ysync" + java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE) + ".log")
                    : logs.resolve(files.getSelectedItem().toString());
            List<Path> targets = new ArrayList<>();
            if (!term.isEmpty() && allDays.isSelected()) {
                for (int i = files.getItemCount() - 1; i >= 0; i--) targets.add(logs.resolve(files.getItemAt(i)));   // 오래된 날짜부터
            } else targets.add(file);
            int mine = ++seq[0];
            if (!term.isEmpty()) status.setText("찾는 중...");
            new SwingWorker<Found, Void>() {
                protected Found doInBackground() throws IOException {
                    return term.isEmpty() ? new Found(filter(tail(file), idx), 0) : search(targets, term, idx);
                }
                protected void done() {
                    if (mine != seq[0]) return;
                    try {
                        Found found = get();
                        String next = found.text().replace("\r", "");
                        // 내용과 검색어가 같으면 그대로 두어 선택이 풀리지 않게 한다
                        if (!next.equals(plainText(area)) || !term.equals(shown[0])) {
                            area.setStyledDocument(colorize(next, term));
                            shown[0] = term;
                            if (follow.isSelected()) area.setCaretPosition(area.getDocument().getLength());
                            else area.setCaretPosition(0);
                        }
                        if (term.isEmpty()) status.setText(file + (Files.exists(file) ? "" : " (아직 없음)"));
                        else status.setText("'" + term + "' " + found.count() + "건 (로그 파일 " + targets.size() + "개)"
                                + (found.count() > SEARCH_LIMIT ? " · 최근 " + SEARCH_LIMIT + "건만 표시" : ""));
                    } catch (Exception e) { status.setText("로그를 읽지 못했습니다: " + rootMessage(e)); }
                }
            }.execute();
        };
        find.addActionListener(e -> refresh.run());
        query.addActionListener(e -> refresh.run());
        allDays.addActionListener(e -> refresh.run());
        query.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { }
            public void removeUpdate(javax.swing.event.DocumentEvent e) {   // 검색어를 지우면 원래 로그로 돌아간다
                if (query.getDocument().getLength() == 0) SwingUtilities.invokeLater(refresh);
            }
        });
        reload.addActionListener(e -> refresh.run());
        level.addActionListener(e -> refresh.run());
        files.addActionListener(e -> { if (!loading[0]) refresh.run(); });

        follow.setOpaque(false);
        allDays.setOpaque(false);
        status.setForeground(Ui.SUB);
        JPanel top = new JPanel(new GridLayout(0, 1, 0, 8));
        top.setOpaque(false);
        top.add(Ui.bar(Ui.bold("파일"), files, Ui.bold("수준"), level, follow, reload, copy));
        top.add(Ui.bar(Ui.bold("검색"), query, find, allDays));
        JScrollPane scroll = new JScrollPane(area);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        Ui.Card c = card(top, scroll);
        c.add(status, BorderLayout.SOUTH);
        return new Panel(c, refresh);
    }

    private static final Color LOG_TEXT = new Color(0xDBE4F3);

    /** 문서의 글자 그대로(줄바꿈 \n). JTextPane.getText()는 Windows에서 \r\n으로 바뀌어 비교에 쓸 수 없다. */
    private static String plainText(JTextPane area) {
        try { return area.getDocument().getText(0, area.getDocument().getLength()); }
        catch (BadLocationException e) { return ""; }
    }

    /** 경고는 노랑, 오류는 빨강. 시각으로 시작하지 않는 줄(스택 트레이스)은 앞 줄 색을 따른다. */
    private static StyledDocument colorize(String text, String term) {
        DefaultStyledDocument doc = new DefaultStyledDocument();
        SimpleAttributeSet normal = color(LOG_TEXT), warn = color(new Color(0xFFD479)), error = color(new Color(0xFF9D94));
        SimpleAttributeSet current = normal;
        try {
            int from = 0;
            while (from < text.length()) {
                int nl = text.indexOf('\n', from);
                int to = nl < 0 ? text.length() : nl + 1;
                String line = text.substring(from, to);
                if (stamped(line))
                    current = line.contains(" ERROR ") ? error : line.contains(" WARN ") ? warn : normal;
                doc.insertString(doc.getLength(), line, current);
                from = to;
            }
        } catch (BadLocationException e) { throw new IllegalStateException(e); }
        if (!term.isEmpty()) {   // 검색어 강조
            SimpleAttributeSet mark = color(new Color(0x0F172A));
            StyleConstants.setBackground(mark, new Color(0xFFD479));
            String lower = text.toLowerCase(Locale.ROOT), key = term.toLowerCase(Locale.ROOT);
            for (int i = lower.indexOf(key); i >= 0; i = lower.indexOf(key, i + key.length()))
                doc.setCharacterAttributes(i, key.length(), mark, false);
        }
        return doc;
    }

    private static SimpleAttributeSet color(Color c) {
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setForeground(a, c);
        return a;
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
            if (stamped(line)) {
                keep = line.contains(" ERROR ") || (level == 1 && line.contains(" WARN "));
            }
            if (keep) sb.append(line).append('\n');
        }
        return sb.toString();
    }

    /** 검색 결과. count는 찾은 기록 수(화면에는 최근 SEARCH_LIMIT건까지). */
    record Found(String text, int count) { }

    private static final int SEARCH_LIMIT = 5000;

    /**
     * 파일들을 준 순서대로 끝까지 읽어 검색어가 든 기록만 모은다(대소문자 무시).
     * 시각으로 시작하지 않는 줄(스택 트레이스 등)은 앞 줄과 한 기록으로 본다.
     */
    static Found search(List<Path> files, String term, int level) throws IOException {
        String key = term.toLowerCase(Locale.ROOT);
        Deque<String> hits = new ArrayDeque<>();
        int[] count = {0};
        StringBuilder entry = new StringBuilder();
        Runnable flush = () -> {
            String e = entry.toString();
            entry.setLength(0);
            if (e.isEmpty() || !e.toLowerCase(Locale.ROOT).contains(key) || filter(e, level).isEmpty()) return;
            count[0]++;
            hits.add(e);
            if (hits.size() > SEARCH_LIMIT) hits.removeFirst();
        };
        for (Path file : files) {
            if (!Files.exists(file)) continue;
            try (BufferedReader in = new BufferedReader(new InputStreamReader(Files.newInputStream(file), StandardCharsets.UTF_8))) {
                for (String line = in.readLine(); line != null; line = in.readLine()) {
                    if (stamped(line)) flush.run();
                    entry.append(line).append('\n');
                }
            }
            flush.run();
        }
        return new Found(String.join("", hits), count[0]);
    }

    private static boolean stamped(String line) {
        return line.length() > 23 && Character.isDigit(line.charAt(0)) && line.charAt(4) == '-';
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
        status.setForeground(Ui.ERR);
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
        Ui.style(t);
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
        for (int i = 0; i < widths.length && i < cm.getColumnCount(); i++) {
            cm.getColumn(i).setPreferredWidth(widths[i]);
            // 창이 좁아도 시각·상태 표시가 "..."으로 줄지 않게 최소 폭을 둔다(긴 마지막 열만 줄어든다).
            if (i < cm.getColumnCount() - 1)
                cm.getColumn(i).setMinWidth(m.getColumnName(i).endsWith("시각") ? 150 : Math.min(widths[i], 100));
        }
        return t;
    }

    private static Ui.Card card(JComponent top, JComponent center) {
        Ui.Card p = new Ui.Card(new BorderLayout(0, 12));
        p.add(top, BorderLayout.NORTH);
        p.add(center, BorderLayout.CENTER);
        return p;
    }
}
