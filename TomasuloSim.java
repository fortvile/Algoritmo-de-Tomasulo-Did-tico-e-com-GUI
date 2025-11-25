import java.util.*;
import java.util.stream.Collectors;

public class TomasuloSim {
    // Configuration
    public final String archMode;
    public final String mtMode;
    private final int robSize;
    private final int rsCount;
    private final int lsbSize;
    public final int fetchWidth;
    public final int issueWidth;
    public final int commitWidth;
    public final int registerCount = 32;

    // State
    public List<Instruction> program = new ArrayList<>();
    public int pc = 0;
    public Map<Integer, Integer> memory = new HashMap<>();
    public Map<String, Integer> registerFile = new HashMap<>();
    public Map<String, Integer> RAT = new HashMap<>(); // Register Alias Table (Reg -> ROB ID)
    public List<ROBEntry> rob;
    public long robEnqueueSeq = 0;
    public List<ReservationStation> rs;
    public List<LSBEntry> lsb;
    public int cycle = 0;

    // Latencies
    private final Map<String, Integer> latencies = Map.of(
        "ADD", 2, "SUB", 2, "MUL", 4, "DIV", 8, 
        "LW", 3, "SW", 2, "BEQ", 1, "NOP", 1
    );

    // Predictor (1-bit)
    public Map<Integer, Boolean> predictor = new HashMap<>();
    
    // Checkpoints for speculation
    public Map<Integer, Checkpoint> checkpoints = new HashMap<>();
    private int nextCheckpointId = 1;

    // Metrics
    public int committedCount = 0;
    public int totalStalls = 0;
    public int branchMispredictions = 0;
    public int totalFetch = 0;

    // Control
    public boolean halted = false;

    public TomasuloSim(String archMode, String mtMode) {
        this.archMode = archMode;
        this.mtMode = mtMode;

        int baseWidth;
        if ("Escalar".equals(archMode)) {
            baseWidth = 1;
            this.robSize = 16;
            this.rsCount = 8;
            this.lsbSize = 8;
        } else { // Superescalar
            baseWidth = 2;
            this.robSize = 32;
            this.rsCount = 16;
            this.lsbSize = 16;
        }

        int widthFactor = "SMT".equals(mtMode) ? 2 : 1;
        this.fetchWidth = baseWidth * widthFactor;
        this.issueWidth = baseWidth * widthFactor;
        this.commitWidth = baseWidth * widthFactor;

        // Initialize structures
        for (int i = 0; i < registerCount; i++) {
            String reg = "R" + i;
            registerFile.put(reg, 0);
            RAT.put(reg, null);
        }

        this.rob = new ArrayList<>(robSize);
        for (int i = 0; i < robSize; i++) this.rob.add(new ROBEntry(i));

        this.rs = new ArrayList<>(rsCount);
        for (int i = 0; i < rsCount; i++) this.rs.add(new ReservationStation(i));

        this.lsb = new ArrayList<>(lsbSize);
        for (int i = 0; i < lsbSize; i++) this.lsb.add(new LSBEntry(i));
    }

    // --- Parser ---
    public void parseProgramText(String text) {
        program.clear();
        int currentPc = 0;
        String[] lines = text.split("\n");

        for (String line : lines) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;

            Instruction instr = new Instruction(currentPc, line);
            
            // Simplistic MIPS-like parser
            String cleanedLine = line.toUpperCase().replace(",", " ").replace("(", " ").replace(")", " ").replaceAll("\\s+", " ").trim();
            String[] parts = cleanedLine.split(" ");
            
            if (parts.length > 0) {
                instr.op = parts[0];

                if (parts[0].matches("ADD|SUB|MUL|DIV")) {
                    if (parts.length >= 4) {
                        instr.rd = parts[1];
                        instr.rs = parts[2];
                        instr.rt = parts[3];
                    }
                } else if (parts[0].matches("LW|SW")) {
                    if (parts.length >= 4) {
                        instr.rt = parts[1];
                        try {
                            instr.imm = Integer.parseInt(parts[2]);
                        } catch (NumberFormatException e) {
                            instr.imm = 0;
                        }
                        instr.rs = parts[3]; // Base register
                    }
                } else if (parts[0].matches("BEQ")) {
                    if (parts.length >= 4) {
                        instr.rs = parts[1];
                        instr.rt = parts[2];
                        try {
                            instr.imm = Integer.parseInt(parts[3]); // Target PC
                        } catch (NumberFormatException e) {
                            instr.imm = currentPc + 4;
                        }
                    }
                } else {
                    instr.op = "NOP";
                }
            } else {
                instr.op = "NOP";
            }
            program.add(instr);
            currentPc += 4; // Assuming 4-byte instruction size
        }

        this.pc = 0;
        this.totalFetch = 0;
        this.halted = false;
        this.cycle = 0;
        this.committedCount = 0;
        this.totalStalls = 0;
        this.branchMispredictions = 0;
        this.robEnqueueSeq = 0;
        this.nextCheckpointId = 1;
    }

    // --- Helpers ---
    private Optional<Integer> findFreeRobIndex() {
        for (int i = 0; i < robSize; i++) {
            if (!rob.get(i).busy) return Optional.of(i);
        }
        return Optional.empty();
    }
    
    private Optional<Integer> findFreeRsIndex() {
        for (int i = 0; i < rsCount; i++) {
            if (!rs.get(i).busy) return Optional.of(i);
        }
        return Optional.empty();
    }
    
    private Optional<Integer> findFreeLsbIndex() {
        for (int i = 0; i < lsbSize; i++) {
            if (!lsb.get(i).busy) return Optional.of(i);
        }
        return Optional.empty();
    }

    private Instruction getInstructionByPC(int pc) {
        return program.stream().filter(i -> i.pc == pc).findFirst().orElse(null);
    }
    
    // --- Pipeline Stages (Lógica do Tomasulo) ---
    
    public int commitStage() {
        int committed = 0;
        
        List<ROBEntry> busyEntries = rob.stream()
            .filter(e -> e.busy)
            .sorted(Comparator.comparing(e -> e.enqueue_seq != null ? e.enqueue_seq : Long.MAX_VALUE))
            .collect(Collectors.toList());

        for (int i = 0; i < Math.min(commitWidth, busyEntries.size()); i++) {
            ROBEntry ent = busyEntries.get(i);
            
            if (!ent.ready) break; // Cannot commit out of order

            // 1. Commit the result
            if ("REG".equals(ent.type) && ent.dest != null) {
                // Check if this ROB entry still holds the destination register's RAT entry
                if (RAT.get(ent.dest) != null && RAT.get(ent.dest).equals(ent.id)) {
                    this.registerFile.put(ent.dest, (Integer) ent.value);
                    this.RAT.put(ent.dest, null);
                }
            } else if ("STORE".equals(ent.type) && ent.value instanceof AbstractMap.SimpleEntry) {
                // STORE commits by writing to memory
                @SuppressWarnings("unchecked")
                AbstractMap.SimpleEntry<Integer, Integer> storeData = (AbstractMap.SimpleEntry<Integer, Integer>) ent.value;
                this.memory.put(storeData.getKey(), storeData.getValue());
            }

            // 2. Clear ROB entry
            ent.busy = false;
            ent.ready = false;
            ent.committed = true;
            
            // 3. Update Instruction state
            Instruction ins = getInstructionByPC(ent.instr_pc);
            if (ins != null) {
                ins.state = "Committed";
                ins.commit_cycle = this.cycle;
            }

            committed++;
            committedCount++;
            
            // Branch checkpoints are released during commit
            if (ent.checkpoint_id != null) {
                checkpoints.remove(ent.checkpoint_id);
            }
        }
        return committed;
    }

    public void writeResultStage() {
        List<AbstractMap.SimpleEntry<Integer, Object>> results = new ArrayList<>();
        
        // --- Process RS results (ALU, BEQ) ---
        for (ReservationStation r : rs) {
            if (r.busy && r.exec_cycles_left == 0 && r.rob_id != null) {
                Object val;
                
                if ("BEQ".equals(r.op)) {
                    boolean taken = (r.Vj != null && r.Vk != null && r.Vj.equals(r.Vk));
                    ROBEntry ent = rob.get(r.rob_id);
                    ent.branch_taken = taken;
                    ent.ready = true; // Branch results in WB, not commit value
                    r.busy = false; // Free RS immediately after WB/resolution
                    continue; // Skip value broadcast for BEQ
                } else {
                    int a = r.Vj != null ? r.Vj : 0;
                    int b = r.Vk != null ? r.Vk : 0;
                    if ("ADD".equals(r.op)) val = a + b;
                    else if ("SUB".equals(r.op)) val = a - b;
                    else if ("MUL".equals(r.op)) val = a * b;
                    else if ("DIV".equals(r.op)) val = (b != 0) ? (a / b) : 0;
                    else val = 0;
                }
                
                results.add(new AbstractMap.SimpleEntry<>(r.rob_id, val));
                r.busy = false;
                // Clear RS
            }
        }
        
        // --- Process LSB results (LW, SW) ---
        for (LSBEntry l : lsb) {
            if (l.busy && l.op != null && l.exec_cycles_left == 0 && l.rob_id != null) {
                Object val = null;
                
                if ("LW".equals(l.op)) {
                    // Load value from memory
                    val = memory.getOrDefault(l.address, 0);
                } else if ("SW".equals(l.op)) {
                    // Store value is the pair (address, value) to be committed to memory
                    val = new AbstractMap.SimpleEntry<>(l.address, l.Vt != null ? l.Vt : 0);
                }
                
                results.add(new AbstractMap.SimpleEntry<>(l.rob_id, val));
                l.busy = false;
                // Clear LSB
            }
        }
        
        // --- CDB Broadcast ---
        for (AbstractMap.SimpleEntry<Integer, Object> result : results) {
            int robId = result.getKey();
            Object value = result.getValue();
            
            // 1. Update ROB
            ROBEntry ent = rob.get(robId);
            if (ent.type != null && !"BRANCH".equals(ent.type)) {
                 ent.value = value;
                 ent.ready = true;
            }
            
            // 2. Update Instruction state
            Instruction ins = getInstructionByPC(ent.instr_pc);
            if (ins != null) {
                ins.state = "WB";
                ins.wb_cycle = this.cycle;
            }

            // 3. Update RS/LSB waiting for this robId
            for (ReservationStation r : rs) {
                if (r.busy) {
                    if (r.Qj != null && r.Qj.equals(robId)) {
                        r.Vj = (Integer) value;
                        r.Qj = null;
                    }
                    if (r.Qk != null && r.Qk.equals(robId)) {
                        r.Vk = (Integer) value;
                        r.Qk = null;
                    }
                }
            }
            for (LSBEntry l : lsb) {
                if (l.busy) {
                    if (l.Qt != null && l.Qt.equals(robId)) {
                        l.Vt = (Integer) value;
                        l.Qt = null;
                    }
                    // Handle address resolution logic (omitted for simplicity, assumes address resolves at issue/commit)
                }
            }
        }
    }

    public void executeStage() {
        // --- RS Execution ---
        for (ReservationStation r : rs) {
            // Can execute if busy and all operands are ready (Qj and Qk are null)
            if (r.busy && r.Qj == null && r.Qk == null && r.exec_cycles_left > 0) {
                r.exec_cycles_left--;
                Instruction ins = getInstructionByPC(r.instr_pc);
                if (ins != null) {
                    if (ins.exec_start == null) ins.exec_start = this.cycle;
                    ins.state = "Executing";
                    if (r.exec_cycles_left == 0) ins.exec_end = this.cycle;
                }
            }
        }
        
        // --- LSB Execution ---
        for (LSBEntry l : lsb) {
            // Load: address must be resolved. Store: address must be resolved and value (Vt) must be ready.
            if (l.busy && l.address != null && (l.op.equals("LW") || (l.op.equals("SW") && l.Qt == null)) && l.exec_cycles_left > 0) {
                l.exec_cycles_left--;
                Instruction ins = getInstructionByPC(l.instr_pc);
                if (ins != null) {
                    if (ins.exec_start == null) ins.exec_start = this.cycle;
                    ins.state = "Executing";
                    if (l.exec_cycles_left == 0) ins.exec_end = this.cycle;
                }
            }
        }
    }

    public int issueStage() {
        int issued = 0;
        
        for (int i = 0; i < issueWidth; i++) {
            Instruction instr = program.stream()
                .filter(ins -> ins.pc == pc && ins.state.equals("NotFetched"))
                .findFirst().orElse(null);

            if (instr == null) {
                // If the instruction at PC is null, maybe the PC was speculative jumped, or program ended.
                if (pc < 0 || pc >= program.size() * 4) break; 
                // Skip if PC points outside program bounds, but might need to advance PC for speculation gaps
                pc += 4; 
                continue;
            }

            // Check for structural hazards
            Optional<Integer> freeRobOpt = findFreeRobIndex();
            if (freeRobOpt.isEmpty()) {
                this.totalStalls++;
                break; // ROB Full
            }
            int freeRobIdx = freeRobOpt.get();
            
            // Store common ROB allocation logic
            ROBEntry robEnt = this.rob.get(freeRobIdx);
            robEnt.busy = true;
            robEnt.instr_pc = instr.pc;
            robEnt.instr_text = instr.text;
            robEnt.enqueue_seq = this.robEnqueueSeq++;

            // --- ALU / BEQ Instructions ---
            if (instr.op.matches("ADD|SUB|MUL|DIV|BEQ|NOP")) {
                Optional<Integer> freeRsOpt = findFreeRsIndex();
                if (freeRsOpt.isEmpty()) {
                    robEnt.busy = false; // Deallocate ROB if RS is full
                    this.robEnqueueSeq--;
                    this.totalStalls++;
                    break; // RS Full
                }
                int freeRsIdx = freeRsOpt.get();
                ReservationStation r = this.rs.get(freeRsIdx);

                // Setup ROB
                robEnt.type = instr.op.equals("BEQ") ? "BRANCH" : "REG";
                robEnt.dest = instr.rd;

                // Setup RS
                r.busy = true;
                r.op = instr.op;
                r.instr_pc = instr.pc;
                r.rob_id = freeRobIdx;
                r.exec_cycles_left = latencies.getOrDefault(instr.op, 2);

                // Get Operands (Qj/Vj, Qk/Vk)
                if (instr.rs != null) {
                    Integer ratRs = RAT.get(instr.rs);
                    if (ratRs != null) r.Qj = ratRs; else r.Vj = registerFile.getOrDefault(instr.rs, 0);
                }
                if (instr.rt != null && !instr.op.matches("LW|SW")) { // rt is 2nd operand for ALU/BEQ
                    Integer ratRt = RAT.get(instr.rt);
                    if (ratRt != null) r.Qk = ratRt; else r.Vk = registerFile.getOrDefault(instr.rt, 0);
                }
                
                // Update RAT (only for result-producing instructions)
                if (instr.rd != null && !"BEQ".equals(instr.op)) {
                    this.RAT.put(instr.rd, freeRobIdx);
                }
                
                instr.rs_id = freeRsIdx;

            // --- LW / SW Instructions ---
            } else if (instr.op.matches("LW|SW")) {
                Optional<Integer> freeLsbOpt = findFreeLsbIndex();
                if (freeLsbOpt.isEmpty()) {
                    robEnt.busy = false; // Deallocate ROB if LSB is full
                    this.robEnqueueSeq--;
                    this.totalStalls++;
                    break; // LSB Full
                }
                int freeLsbIdx = freeLsbOpt.get();
                LSBEntry l = this.lsb.get(freeLsbIdx);

                // Setup ROB
                robEnt.type = instr.op.equals("LW") ? "REG" : "STORE";
                robEnt.dest = instr.rt; // Destination is rt for LW

                // Setup LSB
                l.busy = true;
                l.op = instr.op;
                l.instr_pc = instr.pc;
                l.rob_id = freeRobIdx;
                l.exec_cycles_left = latencies.getOrDefault(instr.op, 3);
                
                // Address calculation (LW/SW base + offset)
                int offset = instr.imm != null ? instr.imm : 0;
                if (instr.rs != null) {
                    Integer ratRs = RAT.get(instr.rs);
                    if (ratRs != null) {
                        // Address is dependent on a prior ROB result (address not yet resolved)
                        l.address = null; 
                        // In a real sim, address calculation would wait for the ROB result
                    } else {
                        // Address is ready
                        l.address = registerFile.getOrDefault(instr.rs, 0) + offset;
                    }
                } else {
                    l.address = offset; // Absolute address if no base register
                }
                
                // SW source value (rt)
                if (instr.op.equals("SW") && instr.rt != null) {
                    Integer ratRt = RAT.get(instr.rt);
                    if (ratRt != null) l.Qt = ratRt; else l.Vt = registerFile.getOrDefault(instr.rt, 0);
                }

                // Update RAT (only for LW, as it writes to a register)
                if (instr.op.equals("LW") && instr.rt != null) {
                    this.RAT.put(instr.rt, freeRobIdx);
                }
                
                instr.lsb_id = freeLsbIdx;

            } else { // NOP or Unknown
                robEnt.type = "REG";
                robEnt.ready = true; // NOPs are immediately ready
                this.pc += 4;
                issued++;
                instr.state = "Issued";
                instr.issue_cycle = this.cycle;
                instr.rob_id = freeRobIdx;
                continue; 
            }
            
            // Instruction allocated successfully
            instr.rob_id = freeRobIdx;
            instr.state = "Issued";
            instr.issue_cycle = this.cycle;
            issued++;
            totalFetch++;

            // --- PC Update / Branch Prediction ---
            if (instr.op.equals("BEQ")) {
                robEnt.speculative = true;
                instr.speculative = true;
                
                // Create Checkpoint
                int cpId = this.nextCheckpointId++;
                Map<String, Integer> ratSnapshot = new HashMap<>(this.RAT);
                checkpoints.put(cpId, new Checkpoint(cpId, ratSnapshot, this.robEnqueueSeq));
                robEnt.checkpoint_id = cpId;
                
                // Predict (1-bit history)
                boolean prediction = predictor.getOrDefault(instr.pc, false);
                if (prediction && instr.imm != null) {
                    this.pc = instr.imm; // Predicted taken
                } else {
                    this.pc += 4; // Predicted not taken
                }
            } else {
                this.pc += 4;
            }
        }
        return issued;
    }

    public void resolveBranches() {
        // Find the oldest ready branch in ROB
        ROBEntry oldestBranch = rob.stream()
            .filter(e -> e.busy && "BRANCH".equals(e.type) && e.ready)
            .min(Comparator.comparing(e -> e.enqueue_seq != null ? e.enqueue_seq : Long.MAX_VALUE))
            .orElse(null);

        if (oldestBranch == null) return;
        
        Instruction instr = getInstructionByPC(oldestBranch.instr_pc);
        if (instr == null) return;

        boolean predicted = predictor.getOrDefault(instr.pc, false);
        boolean actual = oldestBranch.branch_taken != null ? oldestBranch.branch_taken : false;
        
        // Update 1-bit predictor
        predictor.put(instr.pc, actual);

        if (predicted != actual) {
            // --- MISPREDICTION: Rollback ---
            branchMispredictions++;
            
            // 1. Restore RAT and PC from Checkpoint
            Integer cpId = oldestBranch.checkpoint_id;
            if (cpId != null && checkpoints.containsKey(cpId)) {
                Checkpoint cp = checkpoints.get(cpId);
                this.RAT = new HashMap<>(cp.RAT);
                this.robEnqueueSeq = cp.enqueue_seq_snapshot;
                
                // Calculate correct PC target
                if (actual && instr.imm != null) {
                    this.pc = instr.imm; // Actually Taken
                } else {
                    this.pc = instr.pc + 4; // Actually Not Taken
                }

                // 2. Flush younger speculative instructions from ROB, RS, LSB
                rob.forEach(e -> {
                    if (e.busy && e.enqueue_seq > oldestBranch.enqueue_seq) {
                        e.busy = false; // Clear ROB entry
                        Instruction flushedIns = getInstructionByPC(e.instr_pc);
                        if (flushedIns != null) {
                            flushedIns.state = "Flushed";
                            flushedIns.speculative = false;
                        }
                    }
                });
                
                rs.forEach(r -> {
                    if (r.busy && r.rob_id != null && rob.get(r.rob_id).enqueue_seq > oldestBranch.enqueue_seq) {
                        r.busy = false;
                    }
                });
                lsb.forEach(l -> {
                    if (l.busy && l.rob_id != null && rob.get(l.rob_id).enqueue_seq > oldestBranch.enqueue_seq) {
                        l.busy = false;
                    }
                });
                
                // 3. Clear checkpoints younger than the mispredicted branch
                checkpoints.keySet().removeIf(id -> id > cpId);

            }
        }
        
        // Mark the branch as non-speculative (will commit soon)
        oldestBranch.speculative = false;
    }


    public Map<String, Integer> step() {
        if (halted) return Map.of();
        
        this.cycle++;
        
        // Check for BEQ completion (needed before WriteResult for branch resolution)
        for (ReservationStation r : rs) {
            if (r.busy && r.op != null && r.op.equals("BEQ") && r.Qj == null && r.Qk == null && r.exec_cycles_left == 0 && r.rob_id != null) {
                // If operands are ready and execution is complete (needed to determine branch outcome)
                // This logic is mostly handled in writeResultStage in the provided Python, but
                // we explicitly run it here to ensure resolution happens before issue/execute if needed.
            }
        }
        
        int committed = commitStage();
        writeResultStage();
        resolveBranches();
        executeStage();
        int issued = issueStage();
        
        // Check for halt condition
        boolean allCommitted = program.stream().allMatch(i -> i.state.matches("Committed|Flushed|NOP"));
        boolean structuresEmpty = rob.stream().noneMatch(e -> e.busy) && 
                                rs.stream().noneMatch(r -> r.busy) && 
                                lsb.stream().noneMatch(l -> l.busy);
        
        if (allCommitted && structuresEmpty) {
             this.halted = true;
        }

        return Map.of(
            "cycle", cycle,
            "committed", committed,
            "issued", issued,
            "stalls", totalStalls
        );
    }

    public void reset() {
        // Reinitialize the simulator
        TomasuloSim newSim = new TomasuloSim(archMode, mtMode);
        this.program = newSim.program;
        this.pc = newSim.pc;
        this.memory = newSim.memory;
        this.registerFile = newSim.registerFile;
        this.RAT = newSim.RAT;
        this.rob = newSim.rob;
        this.robEnqueueSeq = newSim.robEnqueueSeq;
        this.rs = newSim.rs;
        this.lsb = newSim.lsb;
        this.cycle = newSim.cycle;
        this.predictor = newSim.predictor;
        this.checkpoints = newSim.checkpoints;
        this.nextCheckpointId = newSim.nextCheckpointId;
        this.committedCount = newSim.committedCount;
        this.totalStalls = newSim.totalStalls;
        this.branchMispredictions = newSim.branchMispredictions;
        this.totalFetch = newSim.totalFetch;
        this.halted = newSim.halted;
    }
}