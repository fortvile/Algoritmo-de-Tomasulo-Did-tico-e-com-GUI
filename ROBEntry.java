public class ROBEntry {
    public int id;
    public boolean busy = false;
    public Integer instr_pc = null;
    public String dest = null;
    // Object: Integer (REG) ou Tuple<Integer, Integer> (STORE: addr, val)
    public Object value = null;
    public boolean ready = false;
    public boolean committed = false;
    public boolean speculative = false;
    public String instr_text = null;
    public String type = null; // REG, STORE, BRANCH
    public Boolean branch_taken = null;
    public Integer checkpoint_id = null;
    public Long enqueue_seq = null;

    public ROBEntry(int id) {
        this.id = id;
    }
}