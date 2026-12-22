import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import javax.swing.*;

/** Opens the game window. Everything inside it is GameScreen. */
public class ChessGUI {
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            JFrame f = new JFrame("JavaChess");
            f.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            f.setContentPane(new GameScreen());
            f.setIconImages(icons());
            f.pack();
            Rectangle room = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
            f.setSize(Math.min(f.getWidth(), room.width), Math.min(f.getHeight(), room.height));
            f.setMinimumSize(new Dimension(Math.min(760, room.width), Math.min(560, room.height)));
            f.setLocationRelativeTo(null);
            f.setVisible(true);
        });
    }

    private static List<Image> icons() {
        List<Image> out = new ArrayList<>();
        for (int px : new int[]{16, 32, 48, 128}) {
            BufferedImage im = new BufferedImage(px, px, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = Ui.smooth(im.getGraphics());
            g.setColor(new Color(0x739552));
            g.fillRoundRect(0, 0, px, px, px / 4, px / 4);
            PieceArt.paint(g, SearchBoard.WN, 0, 0, px);
            g.dispose();
            out.add(im);
        }
        return out;
    }
}
