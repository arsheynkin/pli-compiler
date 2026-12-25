package pli.ide;

import javax.swing.Icon;
import java.awt.*;
import java.awt.geom.*;

/** The IDE's toolbar and panel icons, drawn as vectors (16 by 16) in the theme's colours. */
final class Icons {
    private Icons() {}

    /** an icon by name; color null: the theme's text colour (read when painted, so it follows the theme) */
    static Icon get(String name, Color color) {
        return new Icon() {
            public void paintIcon(Component c, Graphics g0, int x, int y) {
                Graphics2D g = (Graphics2D) g0.create();
                g.translate(x, y);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                Color col = color != null ? color : Theme.c().text;
                if (c != null && !c.isEnabled()) col = Theme.c().textDim;
                g.setColor(col);
                g.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                draw(name, g, col);
                g.dispose();
            }

            public int getIconWidth() { return 16; }

            public int getIconHeight() { return 16; }
        };
    }

    private static void draw(String name, Graphics2D g, Color col) {
        switch (name) {
            case "new": {
                Path2D p = new Path2D.Double();
                p.moveTo(3.5, 1.5); p.lineTo(9.5, 1.5); p.lineTo(12.5, 4.5); p.lineTo(12.5, 14.5); p.lineTo(3.5, 14.5); p.closePath();
                g.draw(p);
                g.draw(new Line2D.Double(9.5, 1.5, 9.5, 4.5));
                g.draw(new Line2D.Double(9.5, 4.5, 12.5, 4.5));
                break;
            }
            case "open": {
                Path2D p = new Path2D.Double();
                p.moveTo(1.5, 3.5); p.lineTo(6, 3.5); p.lineTo(7.5, 5); p.lineTo(13.5, 5); p.lineTo(13.5, 7);
                g.draw(p);
                Path2D q = new Path2D.Double();
                q.moveTo(1.5, 3.5); q.lineTo(1.5, 13.5); q.lineTo(12.5, 13.5); q.lineTo(14.8, 7.5); q.lineTo(4, 7.5); q.lineTo(1.5, 13.5);
                g.draw(q);
                break;
            }
            case "save": {
                g.draw(new RoundRectangle2D.Double(2, 2, 12, 12, 2.5, 2.5));
                g.draw(new Rectangle2D.Double(5, 2, 6, 4));
                g.draw(new Rectangle2D.Double(4.5, 9, 7, 5));
                break;
            }
            case "compile": {
                // a hammer
                g.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Line2D.Double(3, 13.5, 9, 7.5));
                Path2D h = new Path2D.Double();
                h.moveTo(7, 4); h.lineTo(10, 1.5); h.lineTo(14.5, 6); h.lineTo(12, 8.5); h.closePath();
                g.fill(h);
                break;
            }
            case "run": {
                Path2D p = new Path2D.Double();
                p.moveTo(4, 2.2); p.lineTo(13.5, 8); p.lineTo(4, 13.8); p.closePath();
                g.fill(p);
                break;
            }
            case "debug": {
                // a bug
                g.fill(new Ellipse2D.Double(4.5, 5, 7, 9));
                g.fill(new Ellipse2D.Double(5.8, 2, 4.4, 4));
                g.draw(new Line2D.Double(2, 7, 4.5, 8));
                g.draw(new Line2D.Double(14, 7, 11.5, 8));
                g.draw(new Line2D.Double(2, 11, 4.5, 10.5));
                g.draw(new Line2D.Double(14, 11, 11.5, 10.5));
                g.draw(new Line2D.Double(2.5, 14.5, 5, 12.5));
                g.draw(new Line2D.Double(13.5, 14.5, 11, 12.5));
                g.setColor(Theme.c().panel);
                g.setStroke(new BasicStroke(1f));
                g.draw(new Line2D.Double(8, 6.5, 8, 13.5));
                break;
            }
            case "stop":
                g.fill(new RoundRectangle2D.Double(3, 3, 10, 10, 3, 3));
                break;
            case "deps": {
                // two chain links
                g.draw(new RoundRectangle2D.Double(1.5, 5.5, 8, 5, 5, 5));
                g.draw(new RoundRectangle2D.Double(6.5, 5.5, 8, 5, 5, 5));
                break;
            }
            case "examples": {
                // a book
                Path2D p = new Path2D.Double();
                p.moveTo(8, 3.5); p.curveTo(6, 2, 3.5, 2, 1.5, 3); p.lineTo(1.5, 13); p.curveTo(3.5, 12, 6, 12, 8, 13.5);
                p.curveTo(10, 12, 12.5, 12, 14.5, 13); p.lineTo(14.5, 3); p.curveTo(12.5, 2, 10, 2, 8, 3.5); p.lineTo(8, 13.5);
                g.draw(p);
                break;
            }
            case "clear": {
                // a broom-like eraser: a circle with a slash
                g.draw(new Ellipse2D.Double(2.5, 2.5, 11, 11));
                g.draw(new Line2D.Double(4.6, 11.4, 11.4, 4.6));
                break;
            }
            case "copy": {
                g.draw(new RoundRectangle2D.Double(5.5, 5.5, 8, 9, 2, 2));
                Path2D p = new Path2D.Double();
                p.moveTo(3.5, 11); p.lineTo(2.5, 11); p.lineTo(2.5, 1.5); p.lineTo(10.5, 1.5); p.lineTo(10.5, 3);
                g.draw(p);
                break;
            }
            case "close":
                g.draw(new Line2D.Double(4.5, 4.5, 11.5, 11.5));
                g.draw(new Line2D.Double(11.5, 4.5, 4.5, 11.5));
                break;
            case "search":
                g.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(new Ellipse2D.Double(2, 2, 8.5, 8.5));
                g.draw(new Line2D.Double(9.5, 9.5, 14, 14));
                break;
            case "up":
                g.draw(new Line2D.Double(3.5, 10, 8, 5.5));
                g.draw(new Line2D.Double(8, 5.5, 12.5, 10));
                break;
            case "down":
                g.draw(new Line2D.Double(3.5, 6, 8, 10.5));
                g.draw(new Line2D.Double(8, 10.5, 12.5, 6));
                break;
            case "sun": {
                g.draw(new Ellipse2D.Double(5, 5, 6, 6));
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4 * i;
                    g.draw(new Line2D.Double(8 + Math.cos(a) * 5.2, 8 + Math.sin(a) * 5.2, 8 + Math.cos(a) * 7, 8 + Math.sin(a) * 7));
                }
                break;
            }
            case "moon": {
                Area a = new Area(new Ellipse2D.Double(2, 2, 12, 12));
                a.subtract(new Area(new Ellipse2D.Double(6, -0.5, 11, 11)));
                g.fill(a);
                break;
            }
            case "stepOver": {
                // an arc over a dot
                g.draw(new Arc2D.Double(2.5, 3, 11, 9, 180, -180, Arc2D.OPEN));
                Path2D p = new Path2D.Double();
                p.moveTo(10.8, 5.2); p.lineTo(13.5, 7.5); p.lineTo(15.3, 4.6);
                g.draw(p);
                g.fill(new Ellipse2D.Double(6, 11, 4, 4));
                break;
            }
            case "stepInto": {
                g.draw(new Line2D.Double(8, 1.5, 8, 9));
                Path2D p = new Path2D.Double();
                p.moveTo(4.8, 6); p.lineTo(8, 9.2); p.lineTo(11.2, 6);
                g.draw(p);
                g.fill(new Ellipse2D.Double(6, 11, 4, 4));
                break;
            }
            case "stepOut": {
                g.draw(new Line2D.Double(8, 10, 8, 2));
                Path2D p = new Path2D.Double();
                p.moveTo(4.8, 5.2); p.lineTo(8, 2); p.lineTo(11.2, 5.2);
                g.draw(p);
                g.fill(new Ellipse2D.Double(6, 11, 4, 4));
                break;
            }
            case "pause":
                g.fill(new RoundRectangle2D.Double(3.5, 3, 3, 10, 1.5, 1.5));
                g.fill(new RoundRectangle2D.Double(9.5, 3, 3, 10, 1.5, 1.5));
                break;
            case "refresh": {
                g.draw(new Arc2D.Double(2.5, 2.5, 11, 11, 60, 290, Arc2D.OPEN));
                Path2D p = new Path2D.Double();
                p.moveTo(10.5, 1.2); p.lineTo(11.8, 3.9); p.lineTo(9, 5.2);
                g.draw(p);
                break;
            }
            case "project": {
                g.draw(new RoundRectangle2D.Double(1.5, 2.5, 13, 11, 2.5, 2.5));
                g.draw(new Line2D.Double(6, 2.5, 6, 13.5));
                break;
            }
            default:
                g.draw(new Rectangle2D.Double(2, 2, 12, 12));
        }
    }
}
