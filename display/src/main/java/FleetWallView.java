import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Map;
import java.util.TreeMap;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.ImageIcon;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import BusSystem.BusImage;

// FleetWallView
// The main View in MVC: the window an OCC operator looks at.
//   Top:    station name, number of active buses, number of CRITICAL alerts
//   Middle: one tile per active bus with its latest screenshot, tag and time
//           (tiles appear and disappear as the broker reports buses joining and leaving)
//   Right:  the most recent CRITICAL image in full, with which bus sent it
// A bus tile gets a red border for 3 seconds after a CRITICAL event.
//
// Swing rule: only the Swing thread can touch the window, so every update from the model
// (which arrives on an Ice thread) is passed over with SwingUtilities.invokeLater.
public class FleetWallView implements FleetModel.Listener {

    // sized so 28 buses (6 per row, 5 rows) fit on a 1920x1080 lab screen without scrolling
    private static final int TILE_WIDTH = 200;
    private static final int TILE_HEIGHT = 112;
    private static final int CRITICAL_WIDTH = 440;

    private FleetModel model;
    private String stationName;

    private JFrame frame;
    private JLabel statusLabel;
    private JPanel grid;
    private JLabel criticalImage;
    private JLabel criticalCaption;

    // busId -> the tile on screen
    private Map<Integer, TilePanel> tilesOnScreen = new TreeMap<>();

    // One tile = picture on top, caption underneath
    private static class TilePanel extends JPanel {
        JLabel picture = new JLabel("no frame yet", SwingConstants.CENTER);
        JLabel caption = new JLabel("", SwingConstants.CENTER);
        long lastCriticalMs = 0;

        TilePanel(int busId) {
            setLayout(new BorderLayout());
            picture.setPreferredSize(new Dimension(TILE_WIDTH, TILE_HEIGHT));
            picture.setForeground(Color.LIGHT_GRAY);
            caption.setForeground(Color.WHITE);
            caption.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13));
            caption.setText("Bus " + busId);
            setBackground(new Color(40, 40, 40));
            add(picture, BorderLayout.CENTER);
            add(caption, BorderLayout.SOUTH);
            setBorder(BorderFactory.createLineBorder(Color.DARK_GRAY, 4));
            // fixed size, so a long caption can't make every tile wider
            setPreferredSize(new Dimension(TILE_WIDTH + 12, TILE_HEIGHT + 48));
        }
    }

    public FleetWallView(String stationName, FleetModel model) {
        this.stationName = stationName;
        this.model = model;
        SwingUtilities.invokeLater(this::buildWindow);
    }

    private void buildWindow() {
        frame = new JFrame("OCC Operator Display - " + stationName);
        // closing the window ends the program, which runs the shutdown hook that unregisters from the broker
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setLayout(new BorderLayout());

        statusLabel = new JLabel();
        statusLabel.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 18));
        statusLabel.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        frame.add(statusLabel, BorderLayout.NORTH);

        // 6 tiles per row, as many rows as needed
        grid = new JPanel(new GridLayout(0, 6, 6, 6));
        grid.setBackground(Color.BLACK);
        // put the grid at the top of a holder panel so the tiles keep their size
        // instead of stretching to fill the whole window when there are only a few buses
        JPanel holder = new JPanel(new BorderLayout());
        holder.setBackground(Color.BLACK);
        holder.add(grid, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(holder);
        scroll.getVerticalScrollBar().setUnitIncrement(20);
        frame.add(scroll, BorderLayout.CENTER);

        JPanel criticalPanel = new JPanel(new BorderLayout());
        criticalPanel.setPreferredSize(new Dimension(CRITICAL_WIDTH + 20, 400));
        criticalPanel.setBackground(new Color(60, 0, 0));
        JLabel criticalTitle = new JLabel("Latest CRITICAL image", SwingConstants.CENTER);
        criticalTitle.setForeground(Color.WHITE);
        criticalTitle.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 18));
        criticalImage = new JLabel("no CRITICAL alerts yet", SwingConstants.CENTER);
        criticalImage.setForeground(Color.LIGHT_GRAY);
        criticalCaption = new JLabel("", SwingConstants.CENTER);
        criticalCaption.setForeground(Color.WHITE);
        criticalCaption.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 15));
        criticalPanel.add(criticalTitle, BorderLayout.NORTH);
        criticalPanel.add(criticalImage, BorderLayout.CENTER);
        criticalPanel.add(criticalCaption, BorderLayout.SOUTH);
        frame.add(criticalPanel, BorderLayout.EAST);

        // buses that joined before the window finished opening are already in the model, add their tiles now
        for (FleetModel.BusTile tile : model.getTiles()) {
            tilesOnScreen.put(tile.busId, new TilePanel(tile.busId));
        }
        rebuildGrid();
        frame.setSize(1800, 1000);
        frame.setExtendedState(JFrame.MAXIMIZED_BOTH); // fill the whole screen
        frame.setVisible(true);

        // every half second, turn red borders back to normal once 3 seconds have passed
        new Timer(500, e -> refreshBorders()).start();
    }

    // ---- the model calls these (on Ice threads), we hand them to the Swing thread ----

    @Override
    public void busJoined(int busId, int activeBuses) {
        SwingUtilities.invokeLater(() -> {
            if (grid == null || tilesOnScreen.containsKey(busId)) {
                return;
            }
            tilesOnScreen.put(busId, new TilePanel(busId));
            rebuildGrid();
        });
    }

    @Override
    public void busLeft(int busId, int activeBuses) {
        SwingUtilities.invokeLater(() -> {
            if (grid == null || tilesOnScreen.remove(busId) == null) {
                return;
            }
            rebuildGrid();
        });
    }

    @Override
    public void frameUpdated(FleetModel.BusTile tile) {
        // decode the jpg here (on the Ice thread) so the Swing thread stays quick
        ImageIcon icon = toIcon(tile.thumbnail, TILE_WIDTH, TILE_HEIGHT);
        // two lines: "Bus 26" on top, "GENERALINTEREST 12:33:51" underneath
        String caption = "<html><center>Bus " + tile.busId + "<br>" + tile.tag + "  " + timeOnly(tile.timestamp)
                + "</center></html>";
        SwingUtilities.invokeLater(() -> {
            TilePanel panel = tilesOnScreen.get(tile.busId);
            if (panel == null) {
                return;
            }
            if (icon != null) {
                panel.picture.setIcon(icon);
                panel.picture.setText(null);
            }
            panel.caption.setText(caption);
        });
    }

    @Override
    public void criticalAlert(BusImage busImage, int totalAlerts) {
        ImageIcon icon = toIcon(busImage.image, CRITICAL_WIDTH, 2000);
        SwingUtilities.invokeLater(() -> {
            if (criticalImage == null) {
                return;
            }
            if (icon != null) {
                criticalImage.setIcon(icon);
                criticalImage.setText(null);
            }
            criticalCaption.setText("CRITICAL from Bus " + busImage.busId + " at " + timeOnly(busImage.timestamp));
            TilePanel panel = tilesOnScreen.get(busImage.busId);
            if (panel != null) {
                panel.lastCriticalMs = System.currentTimeMillis();
                panel.setBorder(BorderFactory.createLineBorder(Color.RED, 4));
            }
            updateStatus();
        });
    }

    // ---- Swing thread helpers ----

    // put the tiles back in the grid in bus id order
    private void rebuildGrid() {
        grid.removeAll();
        for (TilePanel panel : tilesOnScreen.values()) {
            grid.add(panel);
        }
        grid.revalidate();
        grid.repaint();
        updateStatus();
    }

    private void updateStatus() {
        statusLabel.setText("Station: " + stationName
                + "     Active buses: " + tilesOnScreen.size()
                + "     CRITICAL alerts: " + model.getCriticalCount()
                + "     Buses: " + tilesOnScreen.keySet());
    }

    private void refreshBorders() {
        long now = System.currentTimeMillis();
        for (TilePanel panel : tilesOnScreen.values()) {
            if (panel.lastCriticalMs != 0 && now - panel.lastCriticalMs > 3000) {
                panel.lastCriticalMs = 0;
                panel.setBorder(BorderFactory.createLineBorder(Color.DARK_GRAY, 4));
            }
        }
    }

    // ---- small utilities ----

    // jpg bytes -> picture that fits inside maxWidth x maxHeight (keeps the shape)
    private static ImageIcon toIcon(byte[] jpg, int maxWidth, int maxHeight) {
        if (jpg == null) {
            return null;
        }
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(jpg));
            if (image == null) {
                return null;
            }
            double scale = Math.min((double) maxWidth / image.getWidth(), (double) maxHeight / image.getHeight());
            int w = Math.max(1, (int) (image.getWidth() * scale));
            int h = Math.max(1, (int) (image.getHeight() * scale));
            return new ImageIcon(image.getScaledInstance(w, h, Image.SCALE_SMOOTH));
        } catch (Exception e) {
            return null;
        }
    }

    // "2026-12-07 14:05:33.120" -> "14:05:33"
    private static String timeOnly(String timestamp) {
        if (timestamp != null && timestamp.length() >= 19) {
            return timestamp.substring(11, 19);
        }
        return timestamp;
    }
}
