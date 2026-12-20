package optimizer.ir;

import frontend.semantic.ValueType;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// 把多条相互依赖的累加语句看成数列。只有能证明次数上界，才用有限差分替换循环。
final class LoopSeries {
    private final Fun f;
    private final List<Ins> body;
    private final Map<Obj, Integer> degrees = new LinkedHashMap<>();
    private final Set<Obj> carried = new HashSet<>();
    private final List<Ins> out = new ArrayList<>();
    private final Map<Integer, Ins> defs = new HashMap<>();
    private final Map<Obj, Ins> stores = new LinkedHashMap<>();
    private Obj counter;
    private Arg first, limit;
    private Op condition;
    private boolean increasing;

    LoopSeries(Fun f, List<Ins> body) {
        this.f = f;
        this.body = body;
    }

    private Arg num(int x) {
        return Arg.imm(x, ValueType.INT);
    }

    private Arg emit(Op op, Arg a, Arg b) {
        if (imm(a) && imm(b)) {
            Integer v = ScalarPass.compute(op, a.value, b.value);
            if (v != null) return num(v);
        }
        Arg c = Arg.temp(f.tempCount++, ValueType.INT);
        out.add(new Ins(op, a, b, c));
        return c;
    }

    private Ins definition(Arg a) {
        return temp(a) ? defs.get(a.temp) : null;
    }

    private boolean step(Arg a, Arg bound, Op op) {
        Ins load = definition(a);
        if (load == null || load.op != LOAD || !scalar(load.a)) return false;
        Obj obj = load.a.obj;
        Ins store = stores.get(obj);
        if (store == null) return false;
        Ins update = definition(store.a);
        if (update == null || (update.op != ADD && update.op != SUB) || !imm(update.b)) return false;
        Ins read = definition(update.a);
        if (read == null || read.op != LOAD || read.a.obj != obj) return false;
        int delta = update.op == ADD ? update.b.value : -update.b.value;
        if (delta != 1 && delta != -1) return false;
        if (op != NE && (delta > 0 ? op != LT && op != LE : op != GT && op != GE)) return false;
        counter = obj;
        first = a;
        limit = bound;
        condition = op;
        increasing = delta > 0;
        return true;
    }

    private boolean match(List<Ins> test, Arg value, boolean inverted) {
        if (body.size() > 96 || test.isEmpty()) return false;
        Set<Obj> multiple = new HashSet<>();
        for (Ins i : body) {
            if (i.op == STORE) {
                if (!scalar(i.c) || i.c.type != ValueType.INT || i.a.type != ValueType.INT) return false;
                if (stores.put(i.c.obj, i) != null) multiple.add(i.c.obj);
            } else {
                if (!definesTemp(i) || i.op == CALL || i.op == SYSTEM || i.c.type != ValueType.INT) return false;
                if (i.op == LOAD && scalar(i.a) && !stores.containsKey(i.a.obj)) carried.add(i.a.obj);
                defs.put(i.c.temp, i);
            }
        }
        if (stores.size() > 12) return false;
        carried.retainAll(stores.keySet());
        for (Ins i : test) {
            if (!definesTemp(i) || i.op == SYSTEM || i.op == CALL || i.op == INDEX || i.op == ADDRESS
                    || i.op == LOAD && !scalar(i.a)) return false;
            defs.put(i.c.temp, i);
        }
        Ins cmp = definition(value);
        if (cmp == null) return false;
        if (cmp.op == LOAD) {
            if (inverted || !step(value, num(0), NE)) return false;
        } else {
            Op op = inverted ? switch (cmp.op) {
                case EQ -> NE;
                case LT -> GE;
                case LE -> GT;
                case GT -> LE;
                case GE -> LT;
                default -> null;
            } : cmp.op;
            if (op == null) return false;
            Op reverse = switch (op) {
                case LT -> GT;
                case GT -> LT;
                case LE -> GE;
                case GE -> LE;
                default -> op;
            };
            if (!step(cmp.a, cmp.b, op) && !step(cmp.b, cmp.a, reverse)) return false;
        }
        if (multiple.contains(counter) || !carried.contains(counter)) return false;
        for (Ins i : test) {
            if (i.op == LOAD && stores.containsKey(i.a.obj) && i.c != first) return false;
        }
        return true;
    }

    // self 是当前变量在表达式中的系数，degree 是其余部分关于迭代次数的次数上界。
    private record Shape(int self, int degree) {}
    private static final Shape CONSTANT = new Shape(0, 0);
    private static final Shape UNKNOWN = new Shape(0, 4);

    private Shape shape(Arg arg, Map<Integer, Shape> temps) {
        return temp(arg) ? temps.getOrDefault(arg.temp, CONSTANT) : CONSTANT;
    }

    private Shape infer(Obj target) {
        Map<Integer, Shape> temps = new HashMap<>();
        Map<Obj, Shape> locals = new HashMap<>();
        for (Ins i : body) {
            Shape a = shape(i.a, temps), b = shape(i.b, temps);
            if (i.op == STORE) {
                locals.put(i.c.obj, a);
                continue;
            }
            Shape r = UNKNOWN;
            if (i.op == LOAD && scalar(i.a)) {
                Obj o = i.a.obj;
                if (locals.containsKey(o)) r = locals.get(o);
                else if (o == target) r = new Shape(1, 0);
                else if (!stores.containsKey(o)) r = CONSTANT;
                else if (degrees.containsKey(o)) r = new Shape(0, degrees.get(o));
            } else if (a.degree <= 3 && b.degree <= 3) {
                if (i.op == ADD || i.op == SUB) {
                    r = new Shape(a.self + (i.op == ADD ? b.self : -b.self), Math.max(a.degree, b.degree));
                } else if (i.op == NEG) r = new Shape(-a.self, a.degree);
                else if (a.self == 0 && b.self == 0) {
                    if (i.op == MUL) r = new Shape(0, a.degree + b.degree);
                    else if (a.degree == 0 && b.degree == 0) r = CONSTANT;
                }
            }
            if (target == null && r.degree > 3) return UNKNOWN;
            temps.put(i.c.temp, r);
        }
        return target == null ? CONSTANT : locals.get(target);
    }

    private boolean analyze() {
        degrees.put(counter, 1);
        boolean progress;
        do {
            progress = false;
            for (Obj o : stores.keySet()) {
                if (degrees.containsKey(o)) continue;
                Shape s = infer(o);
                int coefficient = carried.contains(o) ? 1 : 0;
                if (s.self != coefficient || s.degree + coefficient > 3) continue;
                degrees.put(o, s.degree + coefficient);
                progress = true;
            }
        } while (progress);
        return degrees.size() == stores.size() && infer(null) == CONSTANT;
    }

    private void sample(Map<Obj, Arg> state) {
        Map<Integer, Arg> temps = new HashMap<>();
        for (Ins old : body) {
            Ins i = rewrite(old, a -> temps.getOrDefault(a.temp, a));
            if (i.op == STORE) state.put(i.c.obj, i.a);
            else if (i.op == LOAD && state.containsKey(i.a.obj)) temps.put(i.c.temp, state.get(i.a.obj));
            else temps.put(i.c.temp, emit(i.op, i.a, i.b));
        }
    }

    private Arg[] coefficients(Arg n, int degree, boolean positive) {
        Arg[] c = {num(1), n, null, null};
        if (degree < 2) return c;
        // 次数最多为 2^32-1。跨度跨过符号位时按无符号数求一半。
        Arg half = emit(DIV, n, num(2)), odd = emit(MOD, n, num(2));
        if (!positive) {
            half = emit(SUB, half, emit(LT, odd, num(0)));
            half = emit(ADD, half, emit(MUL, emit(LT, n, num(0)), num(Integer.MIN_VALUE)));
            odd = emit(MUL, odd, odd);
        }
        c[2] = emit(MUL, half, emit(ADD, n, emit(SUB, odd, num(1))));
        if (degree == 3) {
            // C(n,3) = C(n,2)*(n-2)/3，整除 3 时用乘法保留低 32 位。
            c[3] = emit(MUL, emit(MUL, c[2], emit(SUB, n, num(2))), num(0xaaaaaaab));
        }
        return c;
    }

    private Arg interpolate(List<Arg> row, Arg[] c) {
        Arg value = row.get(0);
        for (int k = 1; k < row.size(); k++) {
            for (int j = 0; j < row.size() - k; j++) {
                row.set(j, emit(SUB, row.get(j + 1), row.get(j)));
            }
            value = emit(ADD, value, emit(MUL, c[k], row.get(0)));
        }
        return value;
    }

    // 调用者保留首次条件判断，以下代码只在至少执行一次时运行。
    List<Ins> reduce(List<Ins> test, Arg value, boolean inverted, Obj zero) {
        if (!match(test, value, inverted) || !analyze()) return null;
        Arg count = increasing ? emit(SUB, limit, first) : emit(SUB, first, limit);
        if (condition == LE || condition == GE) count = emit(ADD, count, num(1));
        Map<Obj, Arg> state = new LinkedHashMap<>();
        Map<Obj, List<Arg>> rows = new LinkedHashMap<>();
        int samples = 0, degree = 0, scratch = 0;
        for (Obj o : stores.keySet()) {
            List<Arg> row = new ArrayList<>();
            if (carried.contains(o)) {
                Arg initial = o == counter ? first : emit(LOAD, Arg.obj(o), null);
                state.put(o, initial);
                row.add(initial);
                degree = Math.max(degree, degrees.get(o));
            } else scratch = Math.max(scratch, degrees.get(o));
            rows.put(o, row);
            samples = Math.max(samples, degrees.get(o) + 1 - row.size());
        }
        for (int k = 0; k < samples; k++) {
            sample(state);
            for (Obj o : rows.keySet()) {
                if (rows.get(o).size() <= degrees.get(o)) rows.get(o).add(state.get(o));
            }
        }
        boolean positive = zero == counter && condition == LT && increasing;
        Arg[] atEnd = coefficients(count, degree, positive);
        Arg[] atLast = coefficients(emit(SUB, count, num(1)), scratch, positive);
        for (Obj o : rows.keySet()) {
            Arg result = o == counter ? limit : interpolate(rows.get(o), carried.contains(o) ? atEnd : atLast);
            if (o == counter && (condition == LE || condition == GE)) {
                result = emit(ADD, limit, num(increasing ? 1 : -1));
            }
            out.add(new Ins(STORE, result, null, Arg.obj(o)));
        }
        return out;
    }

    // 闭区间上界取到 int 极值时计数器会回绕，保留原循环的非终止行为。
    void repeatOnWrap(List<Ins> code, Arg head) {
        if (condition != LE && condition != GE) return;
        int end = increasing ? Integer.MAX_VALUE : Integer.MIN_VALUE;
        if (imm(limit) && limit.value != end) return;
        Arg test = Arg.temp(f.tempCount++, ValueType.INT);
        code.add(new Ins(EQ, limit, num(end), test));
        code.add(new Ins(BRANCH, test, head, null));
    }
}
