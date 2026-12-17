package kr.co.rotex.ysync.app;

import com.formdev.flatlaf.FlatLightLaf;

import javax.swing.*;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableCellRenderer;
import java.awt.*;

/** 화면 공통 모양: 색, 글꼴, 카드 패널, 버튼, 상태 표시(칩), 표. 동작은 담지 않는다. */
final class Ui {
    static final Color GROUND = new Color(0xF3F5F9);
    static final Color SIDE = new Color(0x0B1F44);
    static final Color SIDE_TEXT = new Color(0xDBE4F3);
    static final Color SIDE_SUB = new Color(0xA9BBDD);
    static final Color LINE = new Color(0xE3E8F0);
    static final Color INK = new Color(0x16213A);
    static final Color SUB = new Color(0x5A667D);
    static final Color ACCENT = new Color(0x1E4FD8);
    static final Color OK = new Color(0x155E33);
    static final Color ERR = new Color(0xA3201A);

    enum Tone {
        OK(0x155E33, 0xE3F3E9), WARN(0x7A4A00, 0xFDEFD2), ERR(0xA3201A, 0xFCE9E7),
        INFO(0x1A43B0, 0xE6EDFD), OFF(0x46526A, 0xE9EDF3);

        final Color fg, bg;

        Tone(int fg, int bg) { this.fg = new Color(fg); this.bg = new Color(bg); }
    }

    private Ui() { }

    /** 화면을 만들기 전에 한 번 호출한다. */
    static void setup() {
        FlatLightLaf.setup();
        Font f = new Font("Malgun Gothic", Font.PLAIN, 13);
        if (!Font.DIALOG.equals(f.getFamily())) UIManager.put("defaultFont", f);   // 없는 PC에서는 기본 글꼴
        UIManager.put("Component.arc", 10);
        UIManager.put("Button.arc", 10);
        UIManager.put("TextComponent.arc", 10);
        UIManager.put("Component.focusColor", new Color(0x9DB4F0));
        UIManager.put("Component.focusedBorderColor", ACCENT);
        UIManager.put("Component.borderColor", new Color(0xC9D2E0));
        UIManager.put("Button.default.background", ACCENT);
        UIManager.put("Button.default.foreground", Color.WHITE);
        UIManager.put("Button.margin", new Insets(6, 14, 6, 14));
        UIManager.put("ToggleButton.margin", new Insets(6, 14, 6, 14));
        UIManager.put("TextComponent.margin", new Insets(4, 8, 4, 8));
        UIManager.put("TableHeader.background", new Color(0xF7F9FC));
        UIManager.put("TableHeader.foreground", new Color(0x46526A));
        UIManager.put("TableHeader.separatorColor", LINE);
        UIManager.put("TableHeader.bottomSeparatorColor", LINE);
        UIManager.put("Table.selectionBackground", new Color(0xDCE6FD));
        UIManager.put("Table.selectionForeground", INK);
        UIManager.put("Table.selectionInactiveBackground", new Color(0xE9EDF3));
        UIManager.put("Table.selectionInactiveForeground", INK);
        UIManager.put("ScrollBar.thumbArc", 999);
        UIManager.put("ScrollBar.width", 12);
    }

    /** 흰 바탕의 둥근 카드. */
    static class Card extends JPanel {
        Card(LayoutManager layout) {
            super(layout);
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            g2.setColor(Color.WHITE);
            g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 18, 18);
            g2.setColor(LINE);
            g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 18, 18);
            g2.dispose();
            super.paintComponent(g);
        }
    }

    /** 색 알약 모양의 상태 표시. 글자가 비면 그리지 않는다. */
    static class Chip extends JLabel {
        private Tone tone = Tone.OFF;

        Chip() {
            setBorder(BorderFactory.createEmptyBorder(2, 11, 3, 11));
            setFont(getFont().deriveFont(Font.BOLD, 12f));
        }

        void show(String text, Tone t) {
            tone = t;
            setForeground(t.fg);
            setText(text);
            repaint();
        }

        @Override protected void paintComponent(Graphics g) {
            if (!getText().isEmpty()) {
                Graphics2D g2 = smooth(g);
                g2.setColor(tone.bg);
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), getHeight(), getHeight());
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /** 왼쪽 메뉴 버튼. 선택되면 흰 바탕. */
    static class NavButton extends JToggleButton {
        NavButton(String text) {
            super(text);
            setHorizontalAlignment(LEFT);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setFont(getFont().deriveFont(Font.BOLD, 14f));
            setBorder(BorderFactory.createEmptyBorder(11, 16, 11, 16));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
            setAlignmentX(LEFT_ALIGNMENT);
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g);
            if (isSelected() || getModel().isRollover()) {
                g2.setColor(isSelected() ? Color.WHITE : new Color(255, 255, 255, 28));
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
            }
            if (isFocusOwner()) {
                g2.setColor(new Color(0x9DB4F0));
                g2.setStroke(new BasicStroke(2f));
                g2.drawRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 12, 12);
            }
            g2.dispose();
            setForeground(isSelected() ? SIDE : SIDE_TEXT);
            super.paintComponent(g);
        }
    }

    static Graphics2D smooth(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        return g2;
    }

    static JButton primary(String text) {
        JButton b = new JButton(text);
        b.putClientProperty("FlatLaf.style", "background: #1e4fd8; foreground: #ffffff; borderColor: #1e4fd8; "
                + "hoverBackground: #1a43b8; pressedBackground: #163a9e; focusedBackground: #1e4fd8; hoverBorderColor: #1a43b8");
        return b;
    }

    static JButton danger(String text) {
        JButton b = new JButton(text);
        b.putClientProperty("FlatLaf.style", "foreground: #a3201a; borderColor: #e6b3af; hoverBorderColor: #d98d87");
        return b;
    }

    static JLabel heading(String text) {
        JLabel l = new JLabel(text);
        l.setFont(l.getFont().deriveFont(Font.BOLD, 15f));
        return l;
    }

    static JLabel sub(String text) {
        JLabel l = new JLabel(text);
        l.setForeground(SUB);
        return l;
    }

    static JLabel bold(String text) {
        JLabel l = new JLabel(text);
        l.setFont(l.getFont().deriveFont(Font.BOLD));
        l.setForeground(new Color(0x46526A));
        return l;
    }

    /** 왼쪽 정렬 도구 줄. */
    static JPanel bar(JComponent... items) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        p.setOpaque(false);
        for (int i = 0; i < items.length; i++) {
            if (i > 0) p.add(Box.createHorizontalStrut(10));
            p.add(items[i]);
        }
        return p;
    }

    /** 카드 안에 넣는 표 스크롤 영역. */
    static JScrollPane scroll(JTable t) {
        JScrollPane s = new JScrollPane(t);
        s.setBorder(BorderFactory.createLineBorder(LINE));
        s.getViewport().setBackground(Color.WHITE);
        return s;
    }

    static void style(JTable t) {
        t.setRowHeight(34);
        t.setShowVerticalLines(false);
        t.setShowHorizontalLines(true);
        t.setGridColor(new Color(0xEDF0F5));
        t.setIntercellSpacing(new Dimension(0, 1));
        t.setFillsViewportHeight(true);
        t.getTableHeader().setPreferredSize(new Dimension(0, 36));
        DefaultTableCellRenderer r = new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable tb, Object v, boolean sel, boolean focus, int row, int col) {
                super.getTableCellRendererComponent(tb, v, sel, focus, row, col);
                setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));
                String s = v == null ? "" : v.toString();
                setToolTipText(s.length() > 20 ? s : null);   // 잘린 긴 내용은 마우스를 올려 본다
                return this;
            }
        };
        t.setDefaultRenderer(Object.class, r);
    }

    /** 지정한 열을 칩으로 그린다. 값(복사·정렬 대상)은 바꾸지 않고 표시만 바꾼다. */
    static void chipColumn(JTable t, String column, java.util.function.Function<String, String> label,
                           java.util.function.Function<String, Tone> tone) {
        TableCellRenderer r = (tb, v, sel, focus, row, col) -> {
            String s = v == null ? "" : v.toString();
            Chip chip = new Chip();
            chip.show(s.isEmpty() ? "" : label.apply(s), tone.apply(s));
            JPanel p = new JPanel(new GridBagLayout());
            p.setBackground(sel ? tb.getSelectionBackground() : tb.getBackground());
            GridBagConstraints g = new GridBagConstraints();
            g.anchor = GridBagConstraints.WEST;
            g.weightx = 1;
            g.insets = new Insets(0, 10, 0, 4);
            p.add(chip, g);
            return p;
        };
        t.getColumn(column).setCellRenderer(r);
    }

    static String jobLabel(String s) {
        return s.equals("MEMBER_DAILY") ? "일배치" : s.equals("CARD_REALTIME") ? "카드" : s;
    }

    static Tone jobTone(String s) {
        return s.equals("CARD_REALTIME") ? Tone.INFO : Tone.OFF;
    }
}
