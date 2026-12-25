package optimizer.ir;

import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// 块入口只保留所有前驱达成一致的值。数组内容和全局变量可能被调用改写。
public final class GlobalValues {
    private GlobalValues() {}

    private static boolean equal(Arg a, Arg b) {
        if (a == null || b == null || a.type != b.type) return false;
        return a == b || temp(a) && temp(b) && a.temp == b.temp
                || imm(a) && imm(b) && a.value == b.value;
    }

    private static Map<Object, Arg> merge(Block b, Map<Block, Map<Object, Arg>> exit) {
        Map<Object, Arg> in = null;
        for (Block prev : b.prev) {
            Map<Object, Arg> values = exit.get(prev);
            if (values == null) continue;
            if (in == null) in = new HashMap<>(values);
            else in.entrySet().removeIf(e -> !equal(e.getValue(), values.get(e.getKey())));
        }
        return in;
    }

    public static boolean run(Fun f, Set<String> pure) {
        Flow flow = new Flow(f);
        int n = f.code.size();
        if (flow.blocks.size() < 2 || (long) n * flow.blocks.size() > 500000) return false;
        Object[] keys = new Object[n];
        for (int k = 0; k < n; k++) {
            Ins i = f.code.get(k);
            if (i.op == LOAD && scalar(i.a)) keys[k] = i.a.obj;
            else if (i.op == STORE && scalar(i.c)) keys[k] = i.c.obj;
            else if (definesTemp(i) && (ScalarPass.COMPUTE.contains(i.op) || i.op == ADDRESS
                    || i.op == INDEX || i.op == CALL && pure.contains(i.a.name))) {
                keys[k] = ScalarPass.expression(i, i.op);
            }
        }

        // 初次到达循环头时回边尚未计算，等数据流收敛后再改写指令。
        Map<Block, Map<Object, Arg>> exit = new HashMap<>();
        Block entry = flow.blocks.get(0);
        boolean changed;
        int rounds = 0;
        do {
            if (++rounds > flow.blocks.size() + 2) return false;
            changed = false;
            for (Block b : flow.blocks) {
                Map<Object, Arg> values = b == entry ? new HashMap<>() : merge(b, exit);
                if (values == null) continue;
                for (int k = b.start; k < b.end; k++) {
                    if (keys[k] == null) continue;
                    Ins i = f.code.get(k);
                    if (i.op == STORE) {
                        if (i.a.type == i.c.type) values.put(keys[k], i.a);
                        else values.remove(keys[k]);
                    } else values.putIfAbsent(keys[k], i.c);
                }
                changed |= !values.equals(exit.put(b, values));
            }
        } while (changed);

        // 只沿单一前驱的正向边转发数组读值。跨写入、调用和循环回边时重新加载。
        Map<Block, Map<Integer, Arg>> memory = new HashMap<>();
        for (Block b : flow.blocks) {
            if (!exit.containsKey(b)) continue;
            Map<Integer, Arg> reads = new HashMap<>();
            if (b != entry && b.prev.size() == 1 && memory.containsKey(b.prev.get(0)))
                reads.putAll(memory.get(b.prev.get(0)));
            memory.put(b, reads);
            Map<Object, Arg> values = b == entry ? new HashMap<>() : merge(b, exit);
            for (int k = b.start; k < b.end; k++) {
                Ins i = f.code.get(k);
                if (i.op == ZERO || i.op == CALL || i.op == SYSTEM || i.op == STORE && !scalar(i.c))
                    reads.clear();
                if (i.op == LOAD && temp(i.a)) {
                    Arg old = reads.putIfAbsent(i.a.temp, i.c);
                    if (old != null && old.type == i.c.type) {
                        f.code.set(k, new Ins(CAST, old, null, i.c));
                        changed = true;
                    }
                }
                if (keys[k] == null) continue;
                if (i.op == STORE) {
                    values.remove(keys[k]);
                    continue;
                }
                Arg value = values.get(keys[k]);
                if (value != null && !equal(value, i.c) && value.type == i.c.type) {
                    f.code.set(k, new Ins(CAST, value, null, i.c));
                    changed = true;
                }
            }
        }
        return changed;
    }
}
