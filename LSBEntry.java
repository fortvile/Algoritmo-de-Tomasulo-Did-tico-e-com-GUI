public class LSBEntry {
    public int id;
    public boolean busy = false;
    public String op = null; // LW or SW
    public Integer address = null;
    public Integer Vt = null;
    public Integer Qt = null;
    public Integer rob_id = null;
    public Integer instr_pc = null;
    public int exec_cycles_left = 0;
    public boolean resolved_address = false;

    public LSBEntry(int id) {
        this.id = id;
    }
}