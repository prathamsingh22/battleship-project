import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.Socket;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;

/**
 * Game window (Swing GUI) for one player.
 * This class only draws the boards and sends button clicks to battleshipServer — the server
 * handles all game rules and tells the client what to display.
 */
public class battleshipClient {
    public static final String DEFAULT_HOST = "localhost";
    public static final int DEFAULT_PORT = battleshipServer.DEFAULT_PORT;

    private static final Color WATER_COLOR = new Color(36, 98, 158);
    private static final Color SHIP_COLOR = new Color(96, 120, 148);
    private static final Color HIT_COLOR = new Color(210, 56, 56);
    private static final Color MISS_COLOR = new Color(180, 194, 208);
    private static final Color PREVIEW_OK = new Color(72, 188, 108);
    private static final Color PREVIEW_BAD = new Color(224, 76, 76);
    private static final Color TARGET_HOVER = new Color(64, 146, 214);

    private final String host;
    private final int port;

    private Socket socket;
    private PrintWriter out;
    private volatile boolean closing = false;

    private JFrame frame;
    private JLabel statusLabel;
    private JButton[][] ownButtons = new JButton[Board.SIZE][Board.SIZE];
    private JButton[][] oppButtons = new JButton[Board.SIZE][Board.SIZE];
    private JButton rotateButton, autoButton, resetButton, surrenderButton, playAgainButton;

    private char[][] ownCells = new char[Board.SIZE][Board.SIZE];
    private char[][] oppCells = new char[Board.SIZE][Board.SIZE];
    private String phase = "WAITING";
    private int myPlayerId = 0;
    private int currentTurn = 0;
    private int nextShipIndex = -1;
    private boolean horizontal = true;
    private int hoverRow = -1, hoverCol = -1;
    private int oppHoverRow = -1, oppHoverCol = -1;

    public battleshipClient(String host, int port) {
        this.host = host;
        this.port = port;
        for (int r = 0; r < Board.SIZE; r++) {
            for (int c = 0; c < Board.SIZE; c++) {
                ownCells[r][c] = Board.WATER;
                oppCells[r][c] = Board.WATER;
            }
        }
    }

    public void start() {
        SwingUtilities.invokeLater(() -> {
            try {
                // On Mac, the default button style ignores background colors, which would hide our
                // water/ship/hit colors. Java's cross-platform style makes the colors show up on every OS.
                UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
            } catch (Exception ignored) {
            }
            buildGui();
            Thread listenerThread = new Thread(this::connectAndListen, "Server-Listener");
            // Mark as a daemon thread so closing the game window actually exits the program.
            listenerThread.setDaemon(true);
            listenerThread.start();
        });
    }

    private void buildGui() {
        frame = new JFrame("Battleship");
        frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        frame.setLayout(new BorderLayout(10, 10));

        statusLabel = new JLabel("Connecting to " + host + ":" + port + "...", SwingConstants.CENTER);
        statusLabel.setFont(new Font("SansSerif", Font.BOLD, 14));
        statusLabel.setBorder(BorderFactory.createEmptyBorder(10, 10, 4, 10));
        frame.add(statusLabel, BorderLayout.NORTH);

        JPanel boardsPanel = new JPanel(new GridLayout(1, 2, 16, 0));
        boardsPanel.setBorder(BorderFactory.createEmptyBorder(4, 12, 4, 12));
        boardsPanel.add(createBoardPanel("YOUR FLEET", ownButtons, true));
        boardsPanel.add(createBoardPanel("OPPONENT'S WATERS", oppButtons, false));
        frame.add(boardsPanel, BorderLayout.CENTER);

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.CENTER, 12, 8));
        rotateButton = new JButton("Rotate: Horizontal");
        autoButton = new JButton("Auto-Place");
        resetButton = new JButton("Reset");
        surrenderButton = new JButton("Surrender");
        playAgainButton = new JButton("Play Again");

        rotateButton.addActionListener(e -> toggleOrientation());
        autoButton.addActionListener(e -> send("AUTO"));
        resetButton.addActionListener(e -> send("RESET"));
        surrenderButton.addActionListener(e -> {
            int choice = JOptionPane.showConfirmDialog(frame, "Are you sure you want to surrender?",
                    "Surrender", JOptionPane.YES_NO_OPTION);
            // Check the phase again after the popup closes in case the game already ended while it was open.
            if (choice == JOptionPane.YES_OPTION && "PLAYING".equals(phase)) {
                send("SURRENDER");
            }
        });
        playAgainButton.addActionListener(e -> {
            if ("GAME_OVER".equals(phase)) {
                // Disable right away so clicking twice doesn't send two rematch requests.
                playAgainButton.setEnabled(false);
                send("REMATCH");
            }
        });

        updateControlsForPhase();
        controls.add(rotateButton);
        controls.add(autoButton);
        controls.add(resetButton);
        controls.add(surrenderButton);
        controls.add(playAgainButton);
        frame.add(controls, BorderLayout.SOUTH);

        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                disconnect();
            }
        });

        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
    }

    private JPanel createBoardPanel(String title, JButton[][] buttons, boolean isOwn) {
        JPanel wrapper = new JPanel(new BorderLayout(4, 4));
        JLabel titleLabel = new JLabel(title, SwingConstants.CENTER);
        titleLabel.setFont(new Font("SansSerif", Font.BOLD, 14));
        wrapper.add(titleLabel, BorderLayout.NORTH);

        JPanel grid = new JPanel(new GridLayout(Board.SIZE + 1, Board.SIZE + 1, 2, 2));
        grid.add(new JLabel(""));
        for (int c = 1; c <= Board.SIZE; c++) {
            grid.add(new JLabel(String.valueOf(c), SwingConstants.CENTER));
        }

        for (int r = 0; r < Board.SIZE; r++) {
            grid.add(new JLabel(String.valueOf((char) ('A' + r)), SwingConstants.CENTER));
            for (int c = 0; c < Board.SIZE; c++) {
                JButton btn = new JButton();
                btn.setPreferredSize(new Dimension(34, 34));
                btn.setMargin(new Insets(0, 0, 0, 0));
                btn.setFont(new Font("SansSerif", Font.BOLD, 12));
                btn.setForeground(Color.WHITE);
                btn.setBackground(WATER_COLOR);
                btn.setFocusPainted(false);

                if (isOwn) {
                    attachOwnCellListeners(btn, r, c);
                } else {
                    attachOpponentCellListeners(btn, r, c);
                }

                buttons[r][c] = btn;
                grid.add(btn);
            }
        }

        wrapper.add(grid, BorderLayout.CENTER);
        return wrapper;
    }

    // Use mousePressed instead of a normal click listener so right-click can rotate ships,
    // and clicks still register even if the mouse moves slightly.
    private void attachOwnCellListeners(JButton btn, int row, int col) {
        btn.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                hoverRow = row;
                hoverCol = col;
                refreshOwnBoardColors();
            }

            @Override
            public void mouseExited(MouseEvent e) {
                hoverRow = -1;
                hoverCol = -1;
                refreshOwnBoardColors();
            }

            @Override
            public void mousePressed(MouseEvent e) {
                if (!"PLACING".equals(phase) || nextShipIndex == -1) return;
                if (SwingUtilities.isRightMouseButton(e)) {
                    toggleOrientation();
                } else if (SwingUtilities.isLeftMouseButton(e)) {
                    send("PLACE " + Board.formatCoordinate(row, col) + " " + (horizontal ? "H" : "V"));
                }
            }
        });
    }

    private void attachOpponentCellListeners(JButton btn, int row, int col) {
        btn.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                oppHoverRow = row;
                oppHoverCol = col;
                refreshOppBoardColors();
            }

            @Override
            public void mouseExited(MouseEvent e) {
                oppHoverRow = -1;
                oppHoverCol = -1;
                refreshOppBoardColors();
            }

            @Override
            public void mousePressed(MouseEvent e) {
                if (!"PLAYING".equals(phase)) return;
                if (SwingUtilities.isLeftMouseButton(e)) {
                    send("FIRE " + Board.formatCoordinate(row, col));
                }
            }
        });
    }

    private void toggleOrientation() {
        horizontal = !horizontal;
        rotateButton.setText("Rotate: " + (horizontal ? "Horizontal" : "Vertical"));
        refreshOwnBoardColors();
    }

    private void updateControlsForPhase() {
        boolean placing = "PLACING".equals(phase);
        boolean canPlaceMore = placing && nextShipIndex != -1;
        boolean playing = "PLAYING".equals(phase);
        rotateButton.setEnabled(canPlaceMore);
        autoButton.setEnabled(canPlaceMore);
        resetButton.setEnabled(placing);
        surrenderButton.setEnabled(playing);
        playAgainButton.setEnabled("GAME_OVER".equals(phase));
    }

    private static void renderGrid(JButton[][] buttons, char[][] cells) {
        for (int r = 0; r < Board.SIZE; r++) {
            for (int c = 0; c < Board.SIZE; c++) {
                styleCell(buttons[r][c], cells[r][c]);
            }
        }
    }

    private static void loadBoard(char[][] target, String payload) {
        int limit = Math.min(payload.length(), Board.SIZE * Board.SIZE);
        for (int i = 0; i < limit; i++) {
            target[i / Board.SIZE][i % Board.SIZE] = payload.charAt(i);
        }
    }

    private void refreshOppBoardColors() {
        renderGrid(oppButtons, oppCells);

        if ("PLAYING".equals(phase) && currentTurn == myPlayerId
                && oppHoverRow != -1 && oppCells[oppHoverRow][oppHoverCol] == Board.WATER) {
            oppButtons[oppHoverRow][oppHoverCol].setBackground(TARGET_HOVER);
        }
    }

    private void refreshOwnBoardColors() {
        renderGrid(ownButtons, ownCells);

        if ("PLACING".equals(phase) && nextShipIndex != -1 && hoverRow != -1) {
            // Check every cell of the ship first so the whole preview turns green or red together.
            // This is just visual so the server still checks if the placement is legal.
            int len = Board.SHIP_LENGTHS[nextShipIndex];
            boolean valid = true;
            for (int i = 0; i < len; i++) {
                int r = horizontal ? hoverRow : hoverRow + i;
                int c = horizontal ? hoverCol + i : hoverCol;
                if (!Board.isInBounds(r, c) || ownCells[r][c] != Board.WATER) {
                    valid = false;
                    break;
                }
            }
            Color previewColor = valid ? PREVIEW_OK : PREVIEW_BAD;
            for (int i = 0; i < len; i++) {
                int r = horizontal ? hoverRow : hoverRow + i;
                int c = horizontal ? hoverCol + i : hoverCol;
                if (Board.isInBounds(r, c)) {
                    ownButtons[r][c].setBackground(previewColor);
                }
            }
        }
    }

    private static void styleCell(JButton btn, char cell) {
        switch (cell) {
            case Board.WATER -> {
                btn.setBackground(WATER_COLOR);
                btn.setText("");
            }
            case Board.HIT -> {
                btn.setBackground(HIT_COLOR);
                btn.setText("X");
            }
            case Board.MISS -> {
                btn.setBackground(MISS_COLOR);
                btn.setText("O");
            }
            default -> {
                // Any other character is a ship letter (C, B, R, S, D).
                btn.setBackground(SHIP_COLOR);
                btn.setText(String.valueOf(cell));
            }
        }
    }

    private void connectAndListen() {
        boolean serverFull = false;
        try {
            socket = new Socket(host, port);
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            // Lock with disconnect() in case the user closes the window before the connection finishes.
            synchronized (this) {
                if (closing) {
                    closeSocketQuietly();
                    return;
                }
                out = new PrintWriter(socket.getOutputStream(), true);
            }

            String line;
            while ((line = in.readLine()) != null) {
                final String msg = line;
                if (line.startsWith("SERVER_FULL:")) {
                    serverFull = true;
                }
                // Run UI updates on Swing's main UI thread, since updating Swing from a background thread can cause glitches.
                SwingUtilities.invokeLater(() -> handleServerMessage(msg));
                if (serverFull) break;
            }
            // Don't show a second "Disconnected" popup if we already showed "Server Full".
            if (!closing && !serverFull) {
                SwingUtilities.invokeLater(() -> {
                    JOptionPane.showMessageDialog(frame, "Disconnected from server.");
                    frame.dispose();
                });
            }
        } catch (IOException e) {
            if (!closing) {
                SwingUtilities.invokeLater(() -> {
                    JOptionPane.showMessageDialog(frame, "Connection error: " + e.getMessage());
                    frame.dispose();
                });
            }
        } finally {
            disconnect();
        }
    }

    private void handleServerMessage(String msg) {
        int sep = msg.indexOf(':');
        if (sep == -1) return;
        String type = msg.substring(0, sep);
        String payload = msg.substring(sep + 1);

        try {
            switch (type) {
                case "ASSIGN" -> {
                    myPlayerId = Integer.parseInt(payload);
                    frame.setTitle("Battleship - Player " + myPlayerId);
                }
                case "PHASE" -> {
                    phase = payload;
                    updateControlsForPhase();
                    refreshOwnBoardColors();
                    refreshOppBoardColors();
                }
                case "TURN" -> {
                    currentTurn = Integer.parseInt(payload);
                    refreshOppBoardColors();
                }
                case "NEXT_SHIP" -> {
                    nextShipIndex = Integer.parseInt(payload);
                    updateControlsForPhase();
                    refreshOwnBoardColors();
                }
                case "OWN_BOARD" -> {
                    loadBoard(ownCells, payload);
                    refreshOwnBoardColors();
                }
                case "OPP_BOARD" -> {
                    loadBoard(oppCells, payload);
                    refreshOppBoardColors();
                }
                case "MSG" -> statusLabel.setText(payload);
                case "SERVER_FULL" -> {
                    JOptionPane.showMessageDialog(frame, payload, "Server Full", JOptionPane.WARNING_MESSAGE);
                    frame.dispose();
                }
            }
        } catch (NumberFormatException ignored) {
            // Ignore bad numbers instead of crashing the UI.
        }
    }

    private synchronized void send(String cmd) {
        if (out != null) out.println(cmd);
    }

    private synchronized void disconnect() {
        closing = true;
        if (out != null) {
            // Tell the server we're leaving before closing the socket so it resets cleanly right away.
            out.println("QUIT");
            out = null;
        }
        closeSocketQuietly();
    }

    private void closeSocketQuietly() {
        try {
            if (socket != null && !socket.isClosed()) socket.close();
        } catch (IOException ignored) {
        }
    }

    public static void main(String[] args) {
        String host = (args.length >= 1) ? args[0] : DEFAULT_HOST;
        int port = DEFAULT_PORT;
        if (args.length >= 2) {
            try {
                port = Integer.parseInt(args[1]);
                if (port < 1 || port > 65535) {
                    throw new NumberFormatException("out of range");
                }
            } catch (NumberFormatException e) {
                System.err.println("Invalid port: " + args[1] + ". Expected an integer between 1 and 65535.");
                System.exit(1);
            }
        }
        new battleshipClient(host, port).start();
    }
}
