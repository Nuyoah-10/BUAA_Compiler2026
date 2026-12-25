package optimizer.ir;

import frontend.semantic.ValueType;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// 在基本块内合并整型乘积。用有序的临时编号表示一个单项式，系数按 int 运算。
public final class Products {
    private final Fun f;
    private final Ins[] defs;
    private final int[] uses;
    private final List<Ins> out = new ArrayList<>();
    private final Map<List<?>, Arg> cache = new HashMap<>();
    private int nodes, cost, products;

    public Products(Fun f) {
        this.f = f;
        defs = new Ins[f.tempCount];
        uses = new int[f.tempCount];
        for (Ins i : f.code) {
            if (definesTemp(i)) defs[i.c.temp] = i;
            if (temp(i.a)) uses[i.a.temp]++;
            if (temp(i.b)) uses[i.b.temp]++;
            if (i.op == STORE && temp(i.c)) uses[i.c.temp]++;
            for (Arg a : i.args) if (temp(a)) uses[a.temp]++;
        }
    }

    private boolean arithmetic(Ins i) {
        return i != null && definesTemp(i) && i.c.type == ValueType.INT
                && (i.op == ADD || i.op == SUB || i.op == NEG || i.op == MUL);
    }

    private int weight(Ins i) {
        if (i.op != MUL) return 1;
        Arg c = imm(i.a) ? i.a : i.b;
        if (!imm(c)) return 3;
        if (Integer.bitCount(c.value) == 1 || c.value == -1) return 1;
        if (Integer.bitCount(c.value - 1) == 1 || Integer.bitCount(c.value + 1) == 1) return 2;
        return 4;
    }

    private Map<List<Integer>, Integer> expand(Arg a, Set<Ins> block, boolean root) {
        if (++nodes > 128) return null;
        Map<List<Integer>, Integer> result = new LinkedHashMap<>();
        if (imm(a)) {
            result.put(List.of(), a.value);
            return result;
        }
        Ins i = defs[a.temp];
        if (!block.contains(i) || !arithmetic(i) || !root && uses[a.temp] != 1) {
            result.put(List.of(a.temp), 1);
            return result;
        }
        cost += weight(i);
        Map<List<Integer>, Integer> left = expand(i.a, block, false);
        if (left == null) return null;
        if (i.op == NEG) {
            left.replaceAll((key, value) -> -value);
            return left;
        }
        Map<List<Integer>, Integer> right = expand(i.b, block, false);
        if (right == null) return null;
        if (i.op != MUL) {
            right.forEach((key, value) -> left.merge(key, i.op == ADD ? value : -value, Integer::sum));
            return left.size() > 48 ? null : left;
        }
        if (temp(i.a) && temp(i.b)) products++;
        if (left.size() * right.size() > 48) return null;
        for (var x : left.entrySet()) {
            for (var y : right.entrySet()) {
                List<Integer> key = new ArrayList<>(x.getKey());
                key.addAll(y.getKey());
                if (key.size() > 4) return null;
                Collections.sort(key);
                result.merge(key, x.getValue() * y.getValue(), Integer::sum);
            }
        }
        return result;
    }

    private Arg number(int n) {
        return Arg.imm(n, ValueType.INT);
    }

    private Arg emit(Op op, Arg a, Arg b) {
        if (imm(b) && b.value == 0) return op == MUL ? b : a;
        if (op == MUL && imm(b) && b.value == 1) return a;
        if (op == ADD && imm(a) && a.value == 0) return b;
        Ins i = new Ins(op, a, b, Arg.temp(f.tempCount, ValueType.INT));
        List<?> key = ScalarPass.expression(i, op);
        Arg value = cache.putIfAbsent(key, i.c);
        if (value != null) return value;
        f.tempCount++;
        out.add(i);
        return i.c;
    }

    // 选出现次数最多的因子 x，递归构造 x * p + q。
    private Arg build(Map<List<Integer>, Integer> terms) {
        Map<Integer, Integer> count = new LinkedHashMap<>();
        for (List<Integer> key : terms.keySet()) {
            for (int v : key) count.merge(v, 1, Integer::sum);
        }
        if (count.isEmpty()) return number(terms.getOrDefault(List.of(), 0));
        Integer x = Collections.max(count.entrySet(), Map.Entry.comparingByValue()).getKey();
        Map<List<Integer>, Integer> p = new LinkedHashMap<>(), q = new LinkedHashMap<>();
        for (var e : terms.entrySet()) {
            List<Integer> key = new ArrayList<>(e.getKey());
            if (key.remove(x)) p.put(key, e.getValue());
            else q.put(key, e.getValue());
        }
        Arg a = defs[x].c, b = build(p), c = build(q);
        if (imm(b) && b.value == -1) return emit(SUB, c, a);
        return emit(ADD, emit(MUL, a, b), c);
    }

    public boolean run() {
        Map<Ins, List<Ins>> changes = new HashMap<>();
        Set<Ins> block = new HashSet<>(), nested = new HashSet<>();
        for (Ins i : f.code) {
            if (i.op == LABEL || i.op == BRANCH || i.op == JUMP || i.op == RETURN) block.clear();
            if (!arithmetic(i)) continue;
            for (Arg a : new Arg[]{i.a, i.b}) {
                if (temp(a) && uses[a.temp] == 1 && block.contains(defs[a.temp])) nested.add(defs[a.temp]);
            }
            block.add(i);
        }
        block.clear();
        for (Ins i : f.code) {
            if (i.op == LABEL || i.op == BRANCH || i.op == JUMP || i.op == RETURN) block.clear();
            if (!arithmetic(i)) continue;
            block.add(i);
            if (nested.contains(i) || i.op == MUL) continue;
            nodes = cost = products = 0;
            Map<List<Integer>, Integer> terms = expand(i.c, block, true);
            if (terms == null || products < 2) continue;
            terms.values().removeIf(v -> v == 0);
            out.clear();
            cache.clear();
            int mark = f.tempCount;
            Arg result = build(terms);
            if (out.stream().mapToInt(this::weight).sum() >= cost) {
                f.tempCount = mark;
                continue;
            }
            out.add(new Ins(CAST, result, null, i.c));
            changes.put(i, new ArrayList<>(out));
        }
        if (changes.isEmpty()) return false;
        List<Ins> code = new ArrayList<>();
        for (Ins i : f.code) {
            if (changes.containsKey(i)) code.addAll(changes.get(i));
            else code.add(i);
        }
        f.code.clear();
        f.code.addAll(code);
        return true;
    }
}
