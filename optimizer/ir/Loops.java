package optimizer.ir;

import frontend.semantic.ValueType;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// 识别 IrGenerator 产生的单入口直线 while。复杂短路、break、continue 和多出口保持原状。
public final class Loops {
    private final Fun f;
    private final Set<String> pure;
    private final Induction induction;
    private final LoopEvaluator evaluator;
    private final List<Ins> code;

    public Loops(Fun f, Set<String> pure) {
        this.f = f;
        this.pure = pure;
        this.code = f.code;
        this.induction = new Induction(f);
        this.evaluator = new LoopEvaluator(f);
    }

    public void run() {
        reduceRecursion();
        LoopBranches branches = new LoopBranches(f);
        branches.evaluate(evaluator);
        branches.split();
        Map<String, Integer> incoming = new HashMap<>();
        for (Ins i : code) {
            if (i.op == BRANCH || i.op == JUMP)
                incoming.merge(i.op == BRANCH ? i.b.name : i.a.name, 1, Integer::sum);
        }
        // 从后往前替换，尚未扫描的指令下标不会改变。
        for (int h = code.size() - 1; h >= 0; h--) {
            if (code.get(h).op != LABEL || h + 6 >= code.size()) continue;
            int branch = endOfStraightLine(h + 1);
            if (branch + 4 >= code.size() || code.get(branch).op != BRANCH
                    || code.get(branch + 1).op != JUMP || code.get(branch + 2).op != LABEL) continue;
            Arg head = code.get(h).a, body = code.get(branch + 2).a;
            if (!code.get(branch).b.name.equals(body.name)
                    || incoming.getOrDefault(body.name, 0) != 1
                    || incoming.getOrDefault(head.name, 0) != 1) continue;
            int start = branch + 3, back = endOfStraightLine(start);
            if (back + 1 >= code.size() || code.get(back).op != JUMP
                    || !code.get(back).a.name.equals(head.name)
                    || code.get(back + 1).op != LABEL
                    || !code.get(branch + 1).a.name.equals(code.get(back + 1).a.name)) continue;

            List<Ins> replacement = counted(h, branch, start, back);
            if (replacement == null) replacement = induction.summarize(h, branch, start, back);
            if (replacement == null) replacement = rotate(h, branch, start, back);
            // 内层循环已完全消去时，去掉唯一出口的空标签，外层可以继续化简。
            String exit = code.get(back + 1).a.name;
            boolean flat = incoming.getOrDefault(exit, 0) == 1
                    && replacement.stream().noneMatch(i -> i.op == LABEL || i.op == JUMP || i.op == BRANCH);
            code.subList(h, back + (flat ? 2 : 1)).clear();
            code.addAll(h, replacement);
        }
        branches.rotate();
    }

    // Recursion 生成的循环，条件为真时返回，为假时更新参数。
    private void reduceRecursion() {
        if (!pure.contains(f.name)) return;
        for (int h = 0; h < code.size(); h++) {
            if (code.get(h).op != LABEL || !code.get(h).a.name.equals("_repeat" + f.name)) continue;
            int b = endOfStraightLine(h + 1);
            if (b + 5 >= code.size() || code.get(b).op != BRANCH || code.get(b + 1).op != JUMP
                    || code.get(b + 2).op != LABEL || !code.get(b).b.name.equals(code.get(b + 2).a.name)) return;
            int ret = endOfStraightLine(b + 3);
            if (ret + 2 >= code.size() || code.get(ret).op != RETURN || code.get(ret + 1).op != LABEL
                    || !code.get(b + 1).a.name.equals(code.get(ret + 1).a.name)) return;
            int start = ret + 2, back = endOfStraightLine(start);
            if (back >= code.size() || code.get(back).op != JUMP
                    || !code.get(back).a.name.equals(code.get(h).a.name)) return;
            LoopSeries series = new LoopSeries(f, code.subList(start, back));
            List<Ins> result = series.reduce(code.subList(h + 1, b), code.get(b).a, true, null);
            if (result == null) return;
            series.repeatOnWrap(result, code.get(h).a);
            result.add(new Ins(JUMP, code.get(b).b, null, null));
            code.subList(start, back + 1).clear();
            code.addAll(start, result);
            return;
        }
    }

    private int endOfStraightLine(int k) {
        while (k < code.size()) {
            Op op = code.get(k).op;
            if (op == BRANCH || op == JUMP || op == LABEL || op == RETURN) break;
            k++;
        }
        return k;
    }

    private static boolean uses(Arg a, Ins producer) {
        return temp(a) && definesTemp(producer) && a.temp == producer.c.temp;
    }

    private static Arg number(int n) {
        return Arg.imm(n, ValueType.INT);
    }

    // 只匹配常量初值、i < 常量、末尾唯一的 i = i + 1。
    private List<Ins> counted(int h, int branch, int start, int back) {
        if (h == 0 || branch != h + 3 || back - start < 3) return null;
        Ins init = induction.initial(h), load = code.get(h + 1), cmp = code.get(h + 2);
        if (init == null || init.op != STORE || !scalar(init.c) || init.c.type != ValueType.INT || !imm(init.a)
                || load.op != LOAD || load.a.obj != init.c.obj || cmp.op != LT || !imm(cmp.b)
                || !uses(cmp.a, load) || !uses(code.get(branch).a, cmp)) return null;
        Ins read = code.get(back - 3), add = code.get(back - 2), store = code.get(back - 1);
        if (read.op != LOAD || read.a.obj != init.c.obj || add.op != ADD || !uses(add.a, read)
                || !imm(add.b) || add.b.value != 1 || store.op != STORE
                || store.c.obj != init.c.obj || !uses(store.a, add)) return null;
        List<Ins> body = code.subList(start, back - 3);
        for (Ins i : body) if (i.op == STORE && i.c.obj == init.c.obj) return null;
        long count = (long) cmp.b.value - init.a.value;
        List<Ins> out = new ArrayList<>();
        if (count <= 0) return out;
        if (new LoopSum(f, out, init.c.obj, body).run(init.a.value, cmp.b, null)) {
            out.add(new Ins(STORE, cmp.b, null, init.c));
            return out;
        }
        if (count > 8 || count * body.size() > 96) return null;
        for (int n = 0; n < count; n++) {
            out.addAll(cloneCode(f, body));
            out.add(new Ins(STORE, number(init.a.value + n + 1), null, init.c));
        }
        return out;
    }

    static List<Ins> cloneCode(Fun f, List<Ins> original) {
        List<Ins> out = new ArrayList<>();
        Map<Integer, Arg> names = new HashMap<>();
        for (Ins old : original) {
            Ins i = rewrite(old, a -> names.getOrDefault(a.temp, a));
            Arg c = i.c;
            if (definesTemp(i)) {
                c = Arg.temp(f.tempCount++, i.c.type);
                names.put(i.c.temp, c);
            }
            out.add(new Ins(i.op, i.a, i.b, c, i.args));
        }
        return out;
    }

    private boolean movable(Ins i, Set<Obj> writes, Set<Integer> variant, boolean safeCall) {
        if (!definesTemp(i) || temp(i.a) && variant.contains(i.a.temp)
                || temp(i.b) && variant.contains(i.b.temp)) return false;
        switch (i.op) {
            case LOAD: return scalar(i.a) && !writes.contains(i.a.obj);
            case ADDRESS: return true;
            case CALL:
                if (!safeCall || !pure.contains(i.a.name)) return false;
                for (Arg a : i.args) if (temp(a) && variant.contains(a.temp)) return false;
                return true;
            case DIV:
            case MOD: return imm(i.b) && i.b.value > 0;
            case SYSTEM: return false;
            default: return true;
        }
    }

    private List<Ins> rotate(int h, int branch, int start, int back) {
        List<Ins> out = new ArrayList<>(), once = new ArrayList<>(), repeated = new ArrayList<>();
        Set<Obj> writes = new HashSet<>();
        Set<Integer> variant = new HashSet<>();
        for (Ins i : code.subList(h + 1, back)) if (i.op == STORE && scalar(i.c)) writes.add(i.c.obj);
        boolean safeCall = true;
        for (Ins i : code.subList(h + 1, branch)) {
            if (i.op == CALL || i.op == SYSTEM) safeCall = false;
        }
        for (Ins i : code.subList(start, back)) {
            if (movable(i, writes, variant, safeCall)) once.add(i);
            else {
                repeated.add(i);
                if (definesTemp(i)) variant.add(i.c.temp);
            }
            if (i.op == SYSTEM || i.op == STORE && !scalar(i.c)
                    || i.op == CALL && !pure.contains(i.a.name)) safeCall = false;
        }
        List<Ins> test = code.subList(h + 1, branch);
        List<Ins> after = new ArrayList<>();
        if (test.stream().noneMatch(i -> i.op == STORE || i.op == CALL || i.op == SYSTEM
                || i.op == LOAD && !scalar(i.a))) {
            new LoopMemory().run(f, once, repeated, after, variant);
        }
        Ins init = induction.initial(h);
        Obj zero = init != null && imm(init.a) && init.a.value == 0 ? init.c.obj : null;
        LoopSeries series = new LoopSeries(f, repeated);
        List<Ins> result = series.reduce(test, code.get(branch).a, false, zero);
        if (result != null) {
            out.addAll(code.subList(h, start));
            out.addAll(once);
            out.addAll(result);
            out.addAll(after);
            series.repeatOnWrap(out, code.get(h).a);
            return out;
        }
        if (init != null && imm(init.a) && repeated.size() <= 120) {
            List<Ins> loop = new ArrayList<>(code.subList(h, start));
            loop.addAll(repeated);
            loop.add(code.get(back));
            List<Ins> evaluated = evaluator.evaluate(h, loop, code.get(back + 1).a);
            if (evaluated != null) {
                out.addAll(code.subList(h, start));
                out.addAll(once);
                out.addAll(evaluated);
                out.addAll(after);
                return out;
            }
        }
        if (test.stream().noneMatch(i -> i.op == STORE)) {
            induction.pointers(once, repeated, variant);
        }
        boolean exact = induction.reachesBound(h, branch, start, back);
        if (once.isEmpty() && !exact) {
            out.add(new Ins(JUMP, code.get(h).a, null, null));
        } else {
            // 保留首轮判断。零次迭代不会执行外提的调用，末尾继续使用原条件。
            List<Ins> first = cloneCode(f, code.subList(h + 1, branch + 1));
            Arg enter = Arg.label("_enter" + code.get(h).a.name);
            out.addAll(first.subList(0, first.size() - 1));
            out.add(new Ins(BRANCH, first.get(first.size() - 1).a, enter, null));
            out.add(code.get(branch + 1));
            out.add(new Ins(LABEL, enter, null, null));
            if (exact && zero != null && code.get(branch - 1).op == LT)
                new Periodic(f, once, repeated).run(zero, first.get(first.size() - 2).b);
            out.addAll(once);
            if (exact && zero != null && code.get(branch - 1).op == LT
                    && new LoopUnroll(f, out).run(init.c, first.get(first.size() - 2).b,
                    code.get(branch + 2).a, repeated)) {
                out.addAll(after);
                return out;
            }
        }
        out.add(code.get(branch + 2));
        out.addAll(repeated);
        out.addAll(code.subList(h, branch + 1));
        if (exact) {
            Ins cmp = code.get(branch - 1);
            out.set(out.size() - 2, new Ins(NE, cmp.a, cmp.b, cmp.c));
        }
        out.addAll(after);
        return out;
    }
}
