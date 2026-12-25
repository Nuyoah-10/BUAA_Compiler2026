package optimizer.ir;

import frontend.semantic.ValueType;
import frontend.semantic.symbol.ObjectSymbol;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// P(i) 为 d 次多项式时，第 d 阶差分为常数。循环外计算初值，循环内只做加法。
public final class Differences {
    private final Fun f;
    private final List<Ins> code;
    private final Map<Integer, Ins> defs = new HashMap<>();
    private final Map<Integer, Integer> degree = new HashMap<>();
    private final List<Ins> init = new ArrayList<>(), update = new ArrayList<>();
    private final Map<Ins, Ins> changes = new HashMap<>();
    private Arg counter;
    private int step;

    public Differences(Fun f) {
        this.f = f;
        code = f.code;
    }

    private Arg emit(List<Ins> list, Op op, Arg a, Arg b) {
        Arg value = Arg.temp(f.tempCount++, ValueType.INT);
        list.add(new Ins(op, a, b, value));
        return value;
    }

    private Arg slot(Arg value) {
        String name = "_diff" + f.tempCount + "_" + f.locals.size();
        ObjectSymbol symbol = new ObjectSymbol(name, ValueType.INT, 0, false, false, false);
        Obj o = new Obj(symbol, name, ValueType.INT, 1, false, List.of());
        f.locals.add(o);
        init.add(new Ins(STORE, value, null, Arg.obj(o)));
        return Arg.obj(o);
    }

    private int degree(Arg a) {
        if (!temp(a) || !defs.containsKey(a.temp)) return 0;
        return degree.getOrDefault(a.temp, 4);
    }

    private int degree(Ins i) {
        if (i.c.type != ValueType.INT) return 4;
        if (i.op == LOAD && i.a.obj == counter.obj) return 1;
        if (i.op == MUL) return degree(i.a) + degree(i.b);
        if (i.op == ADD || i.op == SUB || i.op == NEG) return Math.max(degree(i.a), degree(i.b));
        return 4;
    }

    private int cost(Arg a, Set<Integer> seen) {
        if (!temp(a) || !defs.containsKey(a.temp) || !seen.add(a.temp)) return 0;
        Ins i = defs.get(a.temp);
        if (i.op == LOAD) return 0;
        int w = 1;
        if (i.op == MUL) {
            Arg k = imm(i.a) ? i.a : i.b;
            if (!imm(k) || Integer.bitCount(k.value) != 1) w = 3;
        }
        return w + cost(i.a, seen) + cost(i.b, seen);
    }

    private Arg evaluate(Arg a, Arg x, Map<Integer, Arg> values) {
        if (!temp(a) || !defs.containsKey(a.temp)) return a;
        if (values.containsKey(a.temp)) return values.get(a.temp);
        Ins i = defs.get(a.temp);
        Arg value = i.op == LOAD ? x : emit(init, i.op, evaluate(i.a, x, values), evaluate(i.b, x, values));
        values.put(a.temp, value);
        return value;
    }

    private void replace(Ins i, int d) {
        Arg[] row = new Arg[d + 1];
        Arg x = emit(init, LOAD, counter, null);
        for (int k = 0; k <= d; k++) {
            if (k > 0) x = emit(init, ADD, x, Arg.imm(step, ValueType.INT));
            row[k] = evaluate(i.c, x, new HashMap<>());
        }
        Arg[] slots = new Arg[d];
        for (int k = 0; k < d; k++) {
            slots[k] = slot(row[0]);
            for (int j = 0; j < d - k; j++) row[j] = emit(init, SUB, row[j + 1], row[j]);
        }
        changes.put(i, new Ins(LOAD, slots[0], null, i.c));
        // 从低阶向高阶更新，右边读到的仍是本轮的旧值。
        for (int k = 0; k < d; k++) {
            Arg old = emit(update, LOAD, slots[k], null);
            Arg diff = k + 1 == d ? row[0] : emit(update, LOAD, slots[k + 1], null);
            update.add(new Ins(STORE, emit(update, ADD, old, diff), null, slots[k]));
        }
    }

    private boolean loop(int start, int end, Map<String, Integer> labels, Map<String, List<Integer>> edges) {
        if (end - start > 200 || end - start < 6) return false;
        Ins cmp = code.get(end - 1), branch = code.get(end);
        if (cmp.op != NE && cmp.op != LT && cmp.op != GT || !temp(cmp.a)
                || !temp(branch.a) || branch.a.temp != cmp.c.temp) return false;
        defs.clear();
        degree.clear();
        init.clear();
        update.clear();
        changes.clear();
        int tail = start, store = -1;
        for (int k = start; k < end; k++) {
            Ins i = code.get(k);
            if (i.op == CALL || i.op == SYSTEM || i.op == RETURN) return false;
            if (i.op == LABEL) {
                for (int from : edges.getOrDefault(i.a.name, List.of())) {
                    if (from < start || from > end || from >= k && !(k == start && from == end)) return false;
                }
                tail = k;
            }
            if (i.op == BRANCH || i.op == JUMP) {
                int to = labels.getOrDefault(i.op == JUMP ? i.a.name : i.b.name, -1);
                if (to <= k || to >= end) return false;
                tail = k;
            }
            if (definesTemp(i)) defs.put(i.c.temp, i);
            if (i.op == STORE && scalar(i.c) && temp(i.a) && i.a.temp == cmp.a.temp) store = k;
        }
        if (store <= tail) return false;
        counter = code.get(store).c;
        Ins add = defs.get(cmp.a.temp);
        if (counter.type != ValueType.INT || add == null || add.op != ADD && add.op != SUB
                || !temp(add.a) || !imm(add.b)) return false;
        Ins read = defs.get(add.a.temp);
        if (read == null || read.op != LOAD || read.a.obj != counter.obj) return false;
        step = add.op == ADD ? add.b.value : -add.b.value;
        if (step == 0) return false;

        List<Ins> candidates = new ArrayList<>();
        Set<Integer> nested = new HashSet<>();
        for (int k = start + 1; k < end; k++) {
            Ins i = code.get(k);
            if (i.op == STORE && i.c.obj == counter.obj && k != store) return false;
            if (!definesTemp(i) || k >= store) continue;
            int d = degree(i);
            if (d > 3) continue;
            degree.put(i.c.temp, d);
            if (temp(i.a)) nested.add(i.a.temp);
            if (temp(i.b)) nested.add(i.b.temp);
            if (d > 0 && i != add && i.op != LOAD) candidates.add(i);
        }
        Map<Ins, Integer> gain = new HashMap<>();
        for (Ins i : candidates) {
            if (nested.contains(i.c.temp)) continue;
            int d = degree(i.c);
            int benefit = cost(i.c, new HashSet<>()) - d;
            if (benefit > 0) gain.put(i, benefit);
        }
        candidates.removeIf(i -> !gain.containsKey(i));
        candidates.sort(Comparator.comparingInt(i -> -gain.get(i)));
        int budget = 5;
        for (Ins i : candidates) {
            int d = degree(i.c);
            if (d > budget || init.size() > 96) continue;
            replace(i, d);
            budget -= d;
        }
        if (changes.isEmpty()) return false;
        for (int k = start; k < store; k++) {
            Ins i = code.get(k);
            if (changes.containsKey(i)) code.set(k, changes.get(i));
        }
        code.addAll(end - 1, update);
        code.addAll(start, init);
        return true;
    }

    public boolean run() {
        boolean changed = false;
        Map<String, Integer> labels = new HashMap<>();
        Map<String, List<Integer>> edges = new HashMap<>();
        for (int k = 0; k < code.size(); k++) {
            Ins i = code.get(k);
            if (i.op == LABEL) labels.put(i.a.name, k);
            if (i.op == JUMP || i.op == BRANCH) {
                String target = i.op == JUMP ? i.a.name : i.b.name;
                edges.computeIfAbsent(target, name -> new ArrayList<>()).add(k);
            }
        }
        for (int k = code.size() - 1; k > 0; k--) {
            Ins i = code.get(k);
            if (i.op != BRANCH) continue;
            int start = labels.getOrDefault(i.b.name, k);
            if (start < k && loop(start, k, labels, edges)) {
                changed = true;
                k = start;
            }
        }
        return changed;
    }
}
