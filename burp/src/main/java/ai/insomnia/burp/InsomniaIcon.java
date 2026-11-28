package ai.insomnia.burp;

import javax.swing.Icon;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;

/**
 * The Insomnia brand mark, drawn as a crisp vector {@link Icon} (a purple
 * crescent "insomnia" moon) so the suite tab's header carries our logo without
 * bundling any image file — the jar stays self-contained. Burp's Montoya API
 * does not let an extension set a per-tab icon, so this is shown inside the
 * panel's branded header row instead.
 */
public final class InsomniaIcon implements Icon {

    private final int size;
    private final Color accent;

    public InsomniaIcon(int size) { this(size, new Color(0x7c, 0x3a, 0xed)); }
    public InsomniaIcon(int size, Color accent) { this.size = size; this.accent = accent; }

    @Override public int getIconWidth()  { return size; }
    @Override public int getIconHeight() { return size; }

    @Override
    public void paintIcon(Component c, Graphics g0, int x, int y) {
        Graphics2D g = (Graphics2D) g0.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            double s = size;
            double pad = s * 0.08;
            double d = s - 2 * pad;

            // Full disc.
            Ellipse2D full = new Ellipse2D.Double(x + pad, y + pad, d, d);
            // Offset disc to subtract -> crescent.
            double off = d * 0.34;
            Ellipse2D cut = new Ellipse2D.Double(x + pad + off, y + pad - off * 0.15, d, d);
            Area crescent = new Area(full);
            crescent.subtract(new Area(cut));

            g.setColor(accent);
            g.fill(crescent);

            // A couple of small "stars" for the insomnia/night motif.
            g.setColor(new Color(0xa8, 0x55, 0xf7));
            double star = Math.max(1.0, s * 0.07);
            g.fillOval((int) (x + s * 0.60), (int) (y + s * 0.22), (int) star, (int) star);
            g.fillOval((int) (x + s * 0.72), (int) (y + s * 0.42), (int) (star * 0.8), (int) (star * 0.8));
        } finally {
            g.dispose();
        }
    }
}
