package optimizer.ir;

import frontend.semantic.ValueType;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// 对整数加减链合并系数。被多处引用的中间结果作为整体保留，避免展开后重复计算。
public final class LinearCombine {
    private final Fun f;
    private final int[] uses;
    private final Ins[] defs;
    private final Set<Ins> nested = new HashSet<>();
    private final Map<Integer, Arg> terms = new LinkedHashMap<>();
    private final Map<Integer, Integer> factors = new HashMap<>();
    private final List<Ins> replacement = new ArrayList<>();
    private int constant, size, multiplies;

    public LinearCombine(Fun f) {
        this.f = f;
        uses = new int[f.tempCount];
        defs = new Ins[f.tempCount];
        for (Ins i : f.code) {
            if (definesTemp(i)) defs[i.c.temp] = i;
            if (temp(i.a)) uses[i.a.temp]++;
            if (temp(i.b)) uses[i.b.temp]++;
            if (i.op == STORE && temp(i.c)) uses[i.c.temp]++;
            for (Arg a : i.args) if (temp(a)) uses[a.temp]++;
        }
    }

    private boolean linear(Ins i) {
        if (i == null || i.c == null || i.c.type != ValueType.INT) return false;
        return i.op == ADD || i.op == SUB || i.op == NEG || i.op == MUL && (imm(i.a) || imm(i.b));
    }

    private void collect(Arg a, int factor, boolean root) {
        if (imm(a)) {
            constant += a.value * factor;
            return;
        }
        Ins i = defs[a.temp];
        if (!linear(i) || !root && (uses[a.temp] != 1 || size >= 128)) {
            terms.putIfAbsent(a.temp, a);
            factors.merge(a.temp, factor, Integer::sum);
            return;
        }
        if (!root) nested.add(i);
        size++;
        if (i.op == MUL) {
            multiplies++;
            if (imm(i.b)) collect(i.a, factor * i.b.value, false);
            else collect(i.b, factor * i.a.value, false);
        } else if (i.op == NEG) collect(i.a, -factor, false);
        else {
            collect(i.a, factor, false);
            collect(i.b, i.op == ADD ? factor : -factor, false);
        }
    }

    private Arg emit(Op op, Arg a, Arg b) {
        if (a == null) return b;
        Arg c = Arg.temp(f.tempCount++, ValueType.INT);
        replacement.add(new Ins(op, a, b, c));
        return c;
    }

    private boolean combine(Ins i) {
        terms.clear();
        factors.clear();
        replacement.clear();
        constant = size = multiplies = 0;
        collect(i.c, 1, true);
        if (size < 2 || terms.size() > 32) return false;
        int mark = f.tempCount;
        Map<Integer, Arg> groups = new LinkedHashMap<>();
        for (Arg term : terms.values()) {
            int factor = factors.get(term.temp);
            if (factor != 0) groups.put(factor, emit(ADD, groups.get(factor), term));
        }
        Arg result = groups.remove(1);
        int products = 0;
        for (Map.Entry<Integer, Arg> e : groups.entrySet()) {
            int c = e.getKey();
            if (c == -1) {
                result = emit(SUB, result == null ? Arg.imm(0, ValueType.INT) : result, e.getValue());
            } else {
                products++;
                Arg part = emit(MUL, e.getValue(), Arg.imm(c, ValueType.INT));
                result = emit(ADD, result, part);
            }
        }
        if (constant != 0 || result == null) result = emit(ADD, result, Arg.imm(constant, ValueType.INT));
        if (replacement.size() + 2 * products >= size + 2 * multiplies) {
            f.tempCount = mark;
            return false;
        }
        replacement.add(new Ins(CAST, result, null, i.c));
        return true;
    }

    public boolean run() {
        Map<Ins, List<Ins>> updates = new HashMap<>();
        for (int k = f.code.size() - 1; k >= 0; k--) {
            Ins i = f.code.get(k);
            if (linear(i) && !nested.contains(i) && combine(i)) updates.put(i, new ArrayList<>(replacement));
        }
        if (updates.isEmpty()) return false;
        List<Ins> out = new ArrayList<>();
        for (Ins i : f.code) {
            if (updates.containsKey(i)) out.addAll(updates.get(i));
            else out.add(i);
        }
        f.code.clear();
        f.code.addAll(out);
        return true;
    }
}
