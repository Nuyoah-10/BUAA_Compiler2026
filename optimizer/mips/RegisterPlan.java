package optimizer.mips;

import midend.ir.IrModule.*;
import optimizer.ir.Flow;
import java.util.*;
import static midend.ir.IrModule.Op.*;

// 跨 jal 的值只能用被调方保存寄存器或栈。t0、t1、t2、t8、t9 留给指令选择。
final class RegisterPlan {
    private static final List<String> SAVED = List.of(
            "$s0", "$s1", "$s2", "$s3", "$s4", "$s5", "$s6", "$s7", "$fp");
    private final Flow flow;
    private final String[] reg;
    private final int[] offsets;
    private final Map<Obj, Integer> arrays = new LinkedHashMap<>();
    final Map<String, Integer> saved = new LinkedHashMap<>();
    final int frameSize;
    final int memoOffset;
    final int[] uses;
    final boolean[] tail;

    RegisterPlan(Fun f, boolean memo) {
        flow = new Flow(f);
        reg = new String[flow.size];
        offsets = new int[flow.size];
        uses = new int[flow.size];
        tail = new boolean[f.code.size()];
        int[] weight = new int[flow.size];
        int[] partner = new int[flow.size];
        int[] benefit = new int[flow.size];
        Arrays.fill(partner, -1);
        BitSet across = new BitSet();
        // 稀疏冲突图，避免按临时值总数申请平方大小的矩阵。
        List<Set<Integer>> graph = new ArrayList<>();
        for (int i = 0; i < flow.size; i++) graph.add(new HashSet<>());
        int args = 0, reserved = 0;
        boolean nonLeaf = false;
        int[] depth = loopDepth(f);
        for (Flow.Block b : flow.blocks) {
            BitSet live = (BitSet) b.out.clone();
            BitSet reads = new BitSet();
            for (int k = b.end - 1; k >= b.start; k--) {
                Ins i = f.code.get(k);
                int d = flow.def(i);
                int cost = 1 << Math.min(9, 3 * depth[k]);
                if (d >= 0) {
                    int src = copySource(i);
                    if (src >= 0 && src != d) {
                        if (cost >= benefit[d]) {
                            partner[d] = src;
                            benefit[d] = cost;
                        }
                        if (cost >= benefit[src]) {
                            partner[src] = d;
                            benefit[src] = cost;
                        }
                    }
                    live.clear(d);
                    for (int v = live.nextSetBit(0); v >= 0; v = live.nextSetBit(v + 1)) {
                        if (v == src) continue;
                        graph.get(d).add(v);
                        graph.get(v).add(d);
                    }
                    weight[d] += cost;
                }
                if (i.op == CALL || i.op == SYSTEM) reserved = Math.max(reserved, i.args.size());
                if (i.op == CALL) {
                    across.or(live);
                    tail[k] = canTailCall(f, k);
                    if (!tail[k]) {
                        nonLeaf = true;
                        args = Math.max(args, i.args.size());
                    }
                }
                reads.clear();
                flow.addUses(reads, i);
                live.or(reads);
                for (int v = reads.nextSetBit(0); v >= 0; v = reads.nextSetBit(v + 1)) {
                    uses[v]++;
                    weight[v] += cost;
                }
            }
        }
        // 参数是隐式定义，入口处同时活跃的参数必须两两冲突。
        if (!flow.blocks.isEmpty()) {
            BitSet entry = flow.blocks.get(0).in;
            for (int a = entry.nextSetBit(0); a >= 0; a = entry.nextSetBit(a + 1)) {
                for (int b = entry.nextSetBit(0); b < a && b >= 0; b = entry.nextSetBit(b + 1)) {
                    graph.get(a).add(b);
                    graph.get(b).add(a);
                }
            }
        }
        List<Integer> order = new ArrayList<>();
        for (int v = 0; v < flow.size; v++) if (weight[v] > 0) order.add(v);
        // 按循环加权引用次数贪心着色。优先处理颜色受限的跨调用值。
        order.sort(Comparator.<Integer>comparingInt(v -> across.get(v) ? 0 : 1)
                .thenComparingInt(v -> -weight[v]).thenComparingInt(v -> -graph.get(v).size()));
        int offset = Math.max(0, args - 4) * 4;
        // 空闲参数寄存器可以存放不跨调用的值。入口参数先固定颜色，避免搬运时覆盖后面的参数。
        List<String> pool = new ArrayList<>(List.of("$t3", "$t4", "$t5", "$t6", "$t7", "$v1"));
        for (int k = reserved; k < 4; k++) {
            String name = "$a" + k;
            if (k < f.params.size() && incoming(f.params.get(k))) {
                int id = flow.id(Arg.obj(f.params.get(k)));
                if (across.get(id)) continue;
                reg[id] = name;
            }
            pool.add(name);
        }
        pool.addAll(SAVED);
        Set<String> busy = new HashSet<>();
        for (int v : order) {
            if (reg[v] != null) continue;
            busy.clear();
            for (int n : graph.get(v)) if (reg[n] != null) busy.add(reg[n]);
            // 复制两端没有冲突时优先使用同一寄存器，省去参数和局部值的搬运。
            String preferred = partner[v] < 0 ? null : reg[partner[v]];
            if (preferred != null && !busy.contains(preferred)
                    && (!across.get(v) || SAVED.contains(preferred))) reg[v] = preferred;
            if (reg[v] == null) {
                for (String r : across.get(v) ? SAVED : pool) {
                    if (busy.contains(r)) continue;
                    reg[v] = r;
                    break;
                }
            }
            if (reg[v] == null) {
                offsets[v] = offset;
                offset += 4;
            }
        }
        Set<Obj> usedArrays = new HashSet<>();
        for (Ins i : f.code) if (i.op == ADDRESS) usedArrays.add(i.a.obj);
        for (Obj obj : f.locals) {
            if (usedArrays.contains(obj) && !obj.symbol.isParam()) {
                arrays.put(obj, offset);
                offset += (obj.count * DataLayout.width(obj.elementType()) + 3) & ~3;
            }
        }
        if (!f.name.equals("main")) {
            for (String r : reg) {
                if (r != null && SAVED.contains(r) && !saved.containsKey(r)) {
                    saved.put(r, offset);
                    offset += 4;
                }
            }
            if (nonLeaf) {
                saved.put("$ra", offset);
                offset += 4;
            }
        }
        memoOffset = offset;
        if (memo) offset += (1 + f.params.size()) * 4;
        frameSize = (offset + 7) & ~7;
    }

    // 复制点上两边的值相同，之后若有一方被改写，会在新定义处建立冲突。
    private int copySource(Ins i) {
        if (i.op == LOAD && Flow.scalar(i.a) || i.op == ADDRESS && i.a.obj.symbol.isParam()
                || i.op == STORE && Flow.scalar(i.c) && i.a.type == i.c.type
                || i.op == CAST && i.a.type == i.c.type) return flow.id(i.a);
        return -1;
    }

    private static int[] loopDepth(Fun f) {
        Map<String, Integer> labels = new HashMap<>();
        int[] depth = new int[f.code.size() + 1];
        for (int k = 0; k < f.code.size(); k++) {
            Ins i = f.code.get(k);
            if (i.op == LABEL) labels.put(i.a.name, k);
            if (i.op == JUMP || i.op == BRANCH) {
                Integer start = labels.get(i.op == JUMP ? i.a.name : i.b.name);
                if (start != null) {
                    depth[start]++;
                    depth[k + 1]--;
                }
            }
        }
        for (int i = 1; i < depth.length; i++) depth[i] += depth[i - 1];
        return depth;
    }

    private static boolean canTailCall(Fun f, int k) {
        Ins i = f.code.get(k);
        if (f.name.equals("main") || i.args.size() > 4 || k + 1 >= f.code.size()) return false;
        // 栈帧回收后不能把本帧中数组的地址传给下一函数。
        for (Arg a : i.args) if (a.isArray()) return false;
        Ins ret = f.code.get(k + 1);
        return ret.op == RETURN && Flow.temp(ret.a) && Flow.temp(i.c)
                && ret.a.temp == i.c.temp && f.type == i.c.type;
    }

    boolean incoming(Obj p) {
        return !flow.blocks.isEmpty() && flow.blocks.get(0).in.get(flow.id(Arg.obj(p)));
    }

    String reg(Arg a) {
        return reg[flow.id(a)];
    }

    int slot(Arg a) {
        return offsets[flow.id(a)];
    }

    int array(Obj o) {
        return arrays.get(o);
    }
}
