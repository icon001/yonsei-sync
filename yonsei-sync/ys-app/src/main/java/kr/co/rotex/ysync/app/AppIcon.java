package kr.co.rotex.ysync.app;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/** "YS" 글자 아이콘(연세 블루 바탕, 흰 글자)을 코드로 그린다. */
final class AppIcon {
    private AppIcon() { }

    static BufferedImage image(int size) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(new Color(0x003876));
        int arc = Math.max(4, size / 4);
        g.fillRoundRect(0, 0, size, size, arc, arc);
        g.setColor(Color.WHITE);
        Font f = new Font(Font.SANS_SERIF, Font.BOLD, Math.round(size * 0.58f));
        g.setFont(f);
        FontMetrics fm = g.getFontMetrics();
        String t = "YS";
        int x = (size - fm.stringWidth(t)) / 2;
        int y = (size - fm.getHeight()) / 2 + fm.getAscent();
        g.drawString(t, x, y);
        g.dispose();
        return img;
    }

    static List<Image> all() {
        List<Image> l = new ArrayList<>();
        for (int s : new int[]{16, 32, 48, 64, 128, 256}) l.add(image(s));
        return l;
    }
}
