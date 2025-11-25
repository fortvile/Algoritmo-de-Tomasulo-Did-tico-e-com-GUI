import java.util.Map;

public class Checkpoint {
    public int id;
    public Map<String, Integer> RAT;
    public long enqueue_seq_snapshot;

    public Checkpoint(int id, Map<String, Integer> RAT, long enqueue_seq_snapshot) {
        this.id = id;
        this.RAT = RAT;
        this.enqueue_seq_snapshot = enqueue_seq_snapshot;
    }
}