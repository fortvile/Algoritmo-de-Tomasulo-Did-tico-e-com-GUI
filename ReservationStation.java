public class ReservationStation {
    public int id;
    public boolean busy = false;
    public String op = null;
    public Integer Vj = null;
    public Integer Vk = null;
    public Integer Qj = null;
    public Integer Qk = null;
    public Integer rob_id = null;
    public Integer instr_pc = null;
    public int exec_cycles_left = 0;

    public ReservationStation(int id) {
        this.id = id;
    }
}