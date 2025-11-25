import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.util.AbstractMap;
import java.awt.event.ActionEvent;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class TomasuloApp extends JFrame {
    private TomasuloSim sim;
    private JTextArea progText;
    private JTextArea regText;
    private JTextArea logText;
    private JLabel metricsLabel;
    
    // JTables for dynamic structures
    private DefaultTableModel instrTableModel;
    private DefaultTableModel robTableModel;
    private DefaultTableModel rsTableModel;
    private DefaultTableModel lsbTableModel;

    private JComboBox<String> archCombo;
    private JComboBox<String> mtCombo;
    private JButton runBtn;

    private String archMode = "Escalar";
    private String mtMode = "IMT";
    private boolean running = false;
    private int runDelay = 300;
    private ScheduledExecutorService executorService;
    
    public TomasuloApp() {
        super("Tomasulo Simulator - Tomasulo v2.0");
        sim = new TomasuloSim(archMode, mtMode);
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        
        createWidgets();
        // Set initial program text
        progText.setText(
            "# Exemplo 1: dependência simples\n" +
            "ADD R1, R2, R3\n" +
            "ADD R4, R1, R5\n" +
            "MUL R6, R7, R8\n" +
            "# Exemplo 2: load/store\n" +
            "SW R2, 0(R3)\n" +
            "LW R1, 0(R3)\n" +
            "# Exemplo 3: branch\n" +
            "ADD R1, R0, R0\n" +
            "BEQ R1, R0, 36\n" + // PC=28 -> Jump to 36
            "ADD R2, R3, R4\n" + // PC=32 (Flushed if taken)
            "SUB R9, R10, R11\n" // PC=36 (Target)
        );
        updateViews();
        pack();
        setVisible(true);
        log("Simulador iniciado. Configure a arquitetura e Carregue o programa.");
    }
    
    private void createWidgets() {
        JPanel mainPanel = new JPanel(new BorderLayout(10, 10));
        mainPanel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        // --- CENTER PANEL (Program + Tables) ---
        JPanel centerPanel = new JPanel(new GridLayout(1, 2, 10, 0));

        // --- Left: Config + Program ---
        JPanel leftPanel = new JPanel(new BorderLayout(0, 5));
        
        // Config and Controls
        JPanel configPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        
        archCombo = new JComboBox<>(new String[]{"Escalar", "Superescalar"});
        archCombo.setSelectedItem(archMode);
        mtCombo = new JComboBox<>(new String[]{"IMT", "BMT", "SMT"});
        mtCombo.setSelectedItem(mtMode);
        
        configPanel.add(new JLabel("Arquitetura:"));
        configPanel.add(archCombo);
        configPanel.add(new JLabel("Multithreading:"));
        configPanel.add(mtCombo);

        // Buttons
        JButton loadBtn = new JButton("Carregar Programa");
        loadBtn.addActionListener(this::loadProgram);
        JButton stepBtn = new JButton("Step (1 ciclo)");
        stepBtn.addActionListener(e -> step());
        runBtn = new JButton("Run");
        runBtn.addActionListener(this::toggleRun);
        JButton resetBtn = new JButton("Reset");
        resetBtn.addActionListener(this::reset);
        
        JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 5));
        buttonPanel.add(loadBtn);
        buttonPanel.add(stepBtn);
        buttonPanel.add(runBtn);
        buttonPanel.add(resetBtn);

        leftPanel.add(configPanel, BorderLayout.NORTH);
        leftPanel.add(buttonPanel, BorderLayout.CENTER);
        
        // Program Text Area
        progText = new JTextArea(15, 40);
        progText.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JScrollPane progScroll = new JScrollPane(progText);
        
        JPanel progContainer = new JPanel(new BorderLayout());
        progContainer.add(new JLabel("Programa MIPS"), BorderLayout.NORTH);
        progContainer.add(progScroll, BorderLayout.CENTER);
        leftPanel.add(progContainer, BorderLayout.SOUTH);

        centerPanel.add(leftPanel);

        // --- Right: Tables ---
        JPanel rightPanel = new JPanel();
        rightPanel.setLayout(new BoxLayout(rightPanel, BoxLayout.Y_AXIS));

        // Instruction Table
        instrTableModel = new DefaultTableModel(new Object[]{"PC", "Instrução", "Estado", "ROB ID", "Issue", "WB", "Commit"}, 0);
        JTable instrTable = new JTable(instrTableModel);
        rightPanel.add(new JLabel("Instruções"));
        rightPanel.add(new JScrollPane(instrTable));
        
        // ROB Table
        robTableModel = new DefaultTableModel(new Object[]{"ID", "Busy", "Tipo", "Dest", "Value", "Ready", "Spec", "Instr"}, 0);
        JTable robTable = new JTable(robTableModel);
        rightPanel.add(new JLabel("ROB"));
        rightPanel.add(new JScrollPane(robTable));

        // RS Table
        rsTableModel = new DefaultTableModel(new Object[]{"ID", "Busy", "Op", "Vj", "Vk", "Qj", "Qk", "ROB"}, 0);
        JTable rsTable = new JTable(rsTableModel);
        rightPanel.add(new JLabel("RS"));
        rightPanel.add(new JScrollPane(rsTable));

        // LSB Table
        lsbTableModel = new DefaultTableModel(new Object[]{"ID", "Busy", "Op", "Addr", "Vt", "Qt", "ROB"}, 0);
        JTable lsbTable = new JTable(lsbTableModel);
        rightPanel.add(new JLabel("LSB"));
        rightPanel.add(new JScrollPane(lsbTable));
        
        centerPanel.add(rightPanel);
        mainPanel.add(centerPanel, BorderLayout.CENTER);

        // --- BOTTOM PANEL (Registers, Log, Metrics) ---
        JPanel bottomPanel = new JPanel(new BorderLayout(0, 5));
        
        // Registers (Architectural + RAT)
        regText = new JTextArea(6, 100);
        regText.setEditable(false);
        regText.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JScrollPane regScroll = new JScrollPane(regText);
        bottomPanel.add(new JLabel("Registradores (Arquitetural) e RAT (Funcional)"), BorderLayout.NORTH);
        bottomPanel.add(regScroll, BorderLayout.CENTER);
        
        // Logs
        logText = new JTextArea(8, 100);
        logText.setEditable(false);
        JScrollPane logScroll = new JScrollPane(logText);
        
        JPanel logContainer = new JPanel(new BorderLayout());
        logContainer.add(new JLabel("Logs e Memória"), BorderLayout.NORTH);
        logContainer.add(logScroll, BorderLayout.CENTER);
        bottomPanel.add(logContainer, BorderLayout.SOUTH);

        mainPanel.add(bottomPanel, BorderLayout.SOUTH);
        
        // Metrics Label (at the very bottom)
        metricsLabel = new JLabel();
        metricsLabel.setBorder(BorderFactory.createEmptyBorder(5, 0, 0, 0));
        mainPanel.add(metricsLabel, BorderLayout.PAGE_END);
        
        setContentPane(mainPanel);
    }
    
    private void log(String message) {
        logText.append(String.format("[C%d] %s%n", sim.cycle, message));
        logText.setCaretPosition(logText.getDocument().getLength());
    }
    
    private void loadProgram(ActionEvent e) {
        if (running) toggleRun(null);

        archMode = (String) archCombo.getSelectedItem();
        mtMode = (String) mtCombo.getSelectedItem();
        
        sim = new TomasuloSim(archMode, mtMode);
        sim.parseProgramText(progText.getText());
        logText.setText("");
        log("Programa carregado | Arch=" + sim.archMode + ", MT=" + sim.mtMode);
        updateViews();
    }
    
    private void reset(ActionEvent e) {
        if (running) toggleRun(null);
        archMode = (String) archCombo.getSelectedItem();
        mtMode = (String) mtCombo.getSelectedItem();
        
        sim = new TomasuloSim(archMode, mtMode);
        sim.parseProgramText(progText.getText()); // Reload original program text
        
        logText.setText("");
        log("Simulador resetado e programa recarregado.");
        updateViews();
    }

    private void step() {
        if (sim.halted) {
            log("Simulação concluída.");
            return;
        }
        Map<String, Integer> results = sim.step();
        log(String.format("Step: Issued=%d, Committed=%d", 
                results.getOrDefault("issued", 0), 
                results.getOrDefault("committed", 0)));
        
        updateViews();
        
        if (sim.halted) {
            log("Simulação concluída em Ciclo " + sim.cycle);
            if (running) toggleRun(null);
        }
    }
    
    private void toggleRun(ActionEvent e) {
        running = !running;
        if (running) {
            runBtn.setText("Pause");
            executorService = Executors.newSingleThreadScheduledExecutor();
            executorService.scheduleAtFixedRate(this::runStep, 0, runDelay, TimeUnit.MILLISECONDS);
        } else {
            runBtn.setText("Run");
            if (executorService != null) {
                executorService.shutdownNow();
            }
        }
    }
    
    private void runStep() {
        SwingUtilities.invokeLater(() -> {
            if (sim.halted) {
                if (running) toggleRun(null);
                return;
            }
            step();
        });
    }

    private void updateViews() {
        // --- 1. Instruções ---
        instrTableModel.setRowCount(0);
        for (Instruction ins : sim.program) {
            instrTableModel.addRow(new Object[]{
                String.format("0x%X", ins.pc),
                ins.text,
                ins.state,
                ins.rob_id != null ? ins.rob_id : "",
                ins.issue_cycle != null ? ins.issue_cycle : "",
                ins.wb_cycle != null ? ins.wb_cycle : "",
                ins.commit_cycle != null ? ins.commit_cycle : ""
            });
        }
        
        // --- 2. ROB ---
        robTableModel.setRowCount(0);
        for (ROBEntry e : sim.rob) {
            if (e.busy) {
                 String val = (e.value instanceof AbstractMap.SimpleEntry) ? "Memoria" : (e.value != null ? e.value.toString() : "");
                 robTableModel.addRow(new Object[]{
                    e.id, 
                    e.busy, 
                    e.type, 
                    e.dest != null ? e.dest : "", 
                    val, 
                    e.ready,
                    e.speculative,
                    e.instr_text != null ? e.instr_text.split(" ")[0] : ""
                 });
            }
        }
        
        // --- 3. RS ---
        rsTableModel.setRowCount(0);
        for (ReservationStation r : sim.rs) {
            if (r.busy) {
                 rsTableModel.addRow(new Object[]{
                    r.id, 
                    r.busy, 
                    r.op, 
                    r.Vj != null ? r.Vj : "", 
                    r.Vk != null ? r.Vk : "", 
                    r.Qj != null ? r.Qj : "", 
                    r.Qk != null ? r.Qk : "",
                    r.rob_id != null ? r.rob_id : ""
                 });
            }
        }

        // --- 4. LSB ---
        lsbTableModel.setRowCount(0);
        for (LSBEntry l : sim.lsb) {
            if (l.busy) {
                 lsbTableModel.addRow(new Object[]{
                    l.id, 
                    l.busy, 
                    l.op, 
                    l.address != null ? String.format("0x%X", l.address) : "Pendente", 
                    l.Vt != null ? l.Vt : "", 
                    l.Qt != null ? l.Qt : "",
                    l.rob_id != null ? l.rob_id : ""
                 });
            }
        }
        
        // --- 5. Registradores (RegFile + RAT) ---
        StringBuilder regBuilder = new StringBuilder();
        StringBuilder ratBuilder = new StringBuilder("RAT: ");
        int cols = 4;
        for (int i = 0; i < sim.registerCount; i++) {
            String reg = "R" + i;
            // Register File
            regBuilder.append(String.format("%s=%-5d", reg, sim.registerFile.getOrDefault(reg, 0)));
            
            // RAT
            Integer robId = sim.RAT.get(reg);
            ratBuilder.append(String.format("%s->%-3s", reg, robId != null ? robId.toString() : "-"));
            
            if ((i + 1) % cols == 0) {
                regBuilder.append("\n");
                ratBuilder.append("\n");
            } else {
                regBuilder.append(" | ");
                ratBuilder.append(" | ");
            }
        }
        regText.setText(regBuilder.toString() + "\n\n" + ratBuilder.toString().trim());

        // --- 6. Metrics ---
        double ipc = sim.cycle > 0 ? (double) sim.committedCount / sim.cycle : 0.0;
        metricsLabel.setText(String.format(
            "Ciclo: %d | PC: 0x%X | Committed Total: %d | IPC: %.2f | Stalls: %d | Mispred: %d | Arch: %s | MT: %s",
            sim.cycle, sim.pc, sim.committedCount, ipc, sim.totalStalls, 
            sim.branchMispredictions, sim.archMode, sim.mtMode
        ));
        
        // --- 7. Memória (Appended to Log) ---
        StringBuilder memBuilder = new StringBuilder("\nMemória (Endereço: Valor):\n");
        sim.memory.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .forEach(entry -> memBuilder.append(String.format("0x%X: %d | ", entry.getKey(), entry.getValue())));
        
        // Only append memory if logText is not too large
        if (logText.getDocument().getLength() < 50000) {
             logText.append(memBuilder.toString());
        }
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(TomasuloApp::new);
    }
}