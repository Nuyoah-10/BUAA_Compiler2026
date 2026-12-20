package optimizer.ir;

import frontend.semantic.ValueType;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// 未知的初值作为符号保留，每行表示常数项和各个初值的系数。
// 仅在能确定全部跳转方向、每一步仍是线性表达式时，才提交计算结果。
final class LoopEvaluator {
    private final Fun f;
    private final Map<Obj, Integer> vars = new LinkedHashMap<>();
    private final Map<Integer, Arg> inputs = new LinkedHashMap<>();
    private final Map<String, Integer> labels = new HashMap<>();
    private final Map<Integer, int[]> temps = new HashMap<>();
    private final Set<Obj> written = new LinkedHashSet<>();
    private int width;
    private int[][] locals;
    private int budget = 4000000;

    LoopEvaluator(Fun f) {
        this.f = f;
    }

    private boolean prepare(int head, List<Ins> loop, Arg exit) {
        vars.clear();
        inputs.clear();
        labels.clear();
        temps.clear();
        written.clear();
        Set<Integer> defined = new HashSet<>();
        labels.put(exit.name, loop.size());
        for (int k = 0; k < loop.size(); k++) {
            Ins i = loop.get(k);
            if (i.op == LABEL) {
                labels.put(i.a.name, k);
                continue;
            }
            if (i.op == JUMP) continue;
            if (i.op == STORE || i.op == LOAD) {
                Arg obj = i.op == STORE ? i.c : i.a;
                if (!scalar(obj) || obj.type != ValueType.INT) return false;
                vars.putIfAbsent(obj.obj, vars.size() + 1);
            } else if (i.op != BRANCH && !ScalarPass.COMPUTE.contains(i.op)) return false;
            if (definesTemp(i)) {
                if (i.c.type != ValueType.INT) return false;
                defined.add(i.c.temp);
            }
            if (temp(i.a) && !defined.contains(i.a.temp)) inputs.put(i.a.temp, i.a);
            if (temp(i.b) && !defined.contains(i.b.temp)) inputs.put(i.b.temp, i.b);
        }
        width = vars.size() + inputs.size() + 1;
        if (width > 17 || !Collections.disjoint(defined, inputs.keySet())) return false;
        locals = new int[vars.size() + 1][width];
        for (int j : vars.values()) locals[j][j] = 1;
        int next = locals.length;
        for (int id : inputs.keySet()) {
            int[] row = new int[width];
            row[next++] = 1;
            temps.put(id, row);
        }
        // 只从入口所在的直线代码段读取最后一次赋给局部变量的常量。
        Set<Obj> seen = new HashSet<>();
        for (int k = head - 1; k >= 0; k--) {
            Ins i = f.code.get(k);
            if (i.op == LABEL || i.op == BRANCH || i.op == RETURN || i.op == JUMP) break;
            if (i.op != STORE || !vars.containsKey(i.c.obj) || !seen.add(i.c.obj) || !imm(i.a)) continue;
            int j = vars.get(i.c.obj);
            locals[j][0] = i.a.value;
            locals[j][j] = 0;
        }
        return true;
    }

    private boolean constant(int[] a) {
        for (int j = 1; j < width; j++) if (a[j] != 0) return false;
        return true;
    }

    private boolean calculate(Op op, int[] a, int[] b, int[] dest) {
        if (op == ADD || op == SUB) {
            for (int j = 0; j < width; j++) dest[j] = op == ADD ? a[j] + b[j] : a[j] - b[j];
        } else if (op == NEG || op == CAST) {
            for (int j = 0; j < width; j++) dest[j] = op == NEG ? -a[j] : a[j];
        } else if (op == MUL) {
            if (!constant(b)) {
                if (!constant(a)) return false;
                int[] tmp = a;
                a = b;
                b = tmp;
            }
            for (int j = 0; j < width; j++) dest[j] = a[j] * b[0];
        } else {
            if (!constant(a) || !constant(b)) return false;
            Integer value = ScalarPass.compute(op, a[0], b[0]);
            if (value == null) return false;
            Arrays.fill(dest, 0);
            dest[0] = value;
        }
        return true;
    }

    private Arg emit(List<Ins> out, Op op, Arg a, Arg b) {
        Arg c = Arg.temp(f.tempCount++, ValueType.INT);
        out.add(new Ins(op, a, b, c));
        return c;
    }

    private List<Ins> result() {
        List<Ins> out = new ArrayList<>();
        Arg[] args = new Arg[width];
        vars.forEach((o, j) -> args[j] = emit(out, LOAD, Arg.obj(o), null));
        int next = locals.length;
        for (Arg a : inputs.values()) args[next++] = a;
        for (Obj o : written) {
            int[] row = locals[vars.get(o)];
            Arg sum = Arg.imm(row[0], ValueType.INT);
            for (int j = 1; j < width; j++) {
                if (row[j] == 0) continue;
                Arg term = row[j] == 1 ? args[j] : emit(out, MUL, args[j], Arg.imm(row[j], ValueType.INT));
                sum = emit(out, ADD, sum, term);
            }
            out.add(new Ins(STORE, sum, null, Arg.obj(o)));
        }
        return out;
    }

    List<Ins> evaluate(int head, List<Ins> loop, Arg exit) {
        if (budget <= 0 || loop.size() > 144 || !prepare(head, loop, exit)) return null;
        int[] x = new int[width], y = new int[width];
        int left = Math.min(budget, 2800000);
        for (int pc = 0; pc < loop.size(); pc++) {
            if (--left < 0) return null;
            budget--;
            Ins i = loop.get(pc);
            if (i.op == LABEL) continue;
            if (i.op == JUMP || i.op == BRANCH) {
                if (i.op == BRANCH && temp(i.a)) {
                    int[] cond = temps.get(i.a.temp);
                    if (cond == null || !constant(cond)) return null;
                    if (cond[0] == 0) continue;
                } else if (i.op == BRANCH && i.a.value == 0) continue;
                Integer target = labels.get(i.op == JUMP ? i.a.name : i.b.name);
                if (target == null) return null;
                pc = target;
                continue;
            }
            int[] a = temp(i.a) ? temps.get(i.a.temp) : x;
            int[] b = temp(i.b) ? temps.get(i.b.temp) : y;
            if (a == null || b == null) return null;
            x[0] = i.a.value;
            y[0] = i.b == null ? 0 : i.b.value;
            if (i.op == STORE) {
                written.add(i.c.obj);
                System.arraycopy(a, 0, locals[vars.get(i.c.obj)], 0, width);
                continue;
            }
            int[] dest = temps.computeIfAbsent(i.c.temp, id -> new int[width]);
            if (i.op == LOAD) System.arraycopy(locals[vars.get(i.a.obj)], 0, dest, 0, width);
            else if (!calculate(i.op, a, b, dest)) return null;
        }
        return result();
    }
}
