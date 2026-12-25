package optimizer.ir;

import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// 同一个布尔临时值可能控制多层循环。若到达分支的每条路径都已确定结果，省去重复判断。
public final class Guards {
    private Guards() {}

    public static boolean run(Fun f) {
        Map<Integer, Integer> counts = new LinkedHashMap<>();
        for (Ins i : f.code) {
            if (i.op == BRANCH && temp(i.a)) counts.merge(i.a.temp, 1, Integer::sum);
        }
        counts.values().removeIf(n -> n < 2);
        if (counts.isEmpty() || (long) counts.size() * f.code.size() > 500000) return false;
        Flow flow = new Flow(f);
        BitSet remove = new BitSet();
        Map<Integer, Ins> jumps = new HashMap<>();
        for (int value : counts.keySet()) {
            // 1 表示可为真，2 表示可为假，3 表示两种情况都可能。
            Map<Block, Integer> in = new HashMap<>();
            Deque<Block> queue = new ArrayDeque<>();
            Block entry = flow.blocks.get(0);
            in.put(entry, 3);
            queue.add(entry);
            while (!queue.isEmpty()) {
                Block b = queue.remove();
                int state = in.get(b);
                for (int k = b.start; k < b.end; k++) {
                    Ins i = f.code.get(k);
                    if (definesTemp(i) && i.c.temp == value) state = 3;
                }
                Ins last = f.code.get(b.end - 1);
                boolean test = last.op == BRANCH && temp(last.a) && last.a.temp == value;
                if (test) {
                    if (state == 1) jumps.put(b.end - 1, new Ins(JUMP, last.b, null, null));
                    else jumps.remove(b.end - 1);
                    remove.set(b.end - 1, state == 2);
                }
                for (int j = 0; j < b.next.size(); j++) {
                    Block next = b.next.get(j);
                    int old = in.getOrDefault(next, 0);
                    int mask = test ? state & (1 << j) : state;
                    if ((mask | old) != old) {
                        in.put(next, mask | old);
                        queue.add(next);
                    }
                }
            }
        }
        if (remove.isEmpty() && jumps.isEmpty()) return false;
        jumps.forEach(f.code::set);
        for (int k = remove.length() - 1; k >= 0; k = remove.previousSetBit(k - 1)) f.code.remove(k);
        return true;
    }
}
