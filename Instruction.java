import java.util.Optional;

public class Instruction {
    public int pc;
    public String text;
    public String op = "";
    public String rd = null;
    public String rs = null;
    public String rt = null;
    public Integer imm = null;
    public String state = "NotFetched";
    public Integer rob_id = null;
    public Integer rs_id = null;
    public Integer lsb_id = null;
    public boolean speculative = false;
    public Integer fetch_cycle = null;
    public Integer issue_cycle = null;
    public Integer exec_start = null;
    public Integer exec_end = null;
    public Integer wb_cycle = null;
    public Integer commit_cycle = null;

    public Instruction(int pc, String text) {
        this.pc = pc;
        this.text = text;
    }
}