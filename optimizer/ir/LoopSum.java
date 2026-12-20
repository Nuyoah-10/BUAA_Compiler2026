package optimizer.ir;

import frontend.semantic.ValueType;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// 对 s = s + p(i) 求和。先检查次数和累加器系数，再用有限差分生成闭式。
final class LoopSum {
    private final Fun f;
    private final List<Ins> out;
    private final Obj counter;
    private final List<Ins> body;
    private Arg acc;

    LoopSum(Fun f, List<Ins> out, Obj counter, List<Ins> body) {
        this.f = f;
        this.out = out;
        this.counter = counter;
        this.body = body;
    }

    private record Form(int degree, boolean hasAcc) {}

    private int degree() {
        Map<Integer, Form> forms = new HashMap<>();
        Form constant = new Form(0, false);
        for (int k = 0; k < body.size() - 1; k++) {
            Ins i = body.get(k);
            if (!definesTemp(i) || i.c.type != ValueType.INT) return -1;
            Form result;
            if (i.op == LOAD && scalar(i.a) && i.a.type == ValueType.INT) {
                result = new Form(i.a.obj == counter ? 1 : 0, i.a.obj == acc.obj);
            } else {
                Form a = imm(i.a) ? constant : temp(i.a) ? forms.get(i.a.temp) : null;
                Form b = imm(i.b) ? constant : temp(i.b) ? forms.get(i.b.temp) : null;
                if (a == null || b == null) return -1;
                if (i.op == MUL && !a.hasAcc && !b.hasAcc) {
                    result = new Form(a.degree + b.degree, false);
                } else if (i.op == ADD && !(a.hasAcc && b.hasAcc) || i.op == SUB && !b.hasAcc) {
                    result = new Form(Math.max(a.degree, b.degree), a.hasAcc || b.hasAcc);
                } else return -1;
            }
            if (result.degree > 2) return -1;
            forms.put(i.c.temp, result);
        }
        Form last = forms.get(body.get(body.size() - 1).a.temp);
        return last != null && last.hasAcc ? last.degree : -1;
    }

    private Arg number(int x) {
        return Arg.imm(x, ValueType.INT);
    }

    private Arg emit(Op op, Arg a, Arg b) {
        Arg c = Arg.temp(f.tempCount++, ValueType.INT);
        out.add(new Ins(op, a, b, c));
        return c;
    }

    private Arg sample(int index) {
        Map<Integer, Arg> values = new HashMap<>();
        for (int k = 0; k < body.size() - 1; k++) {
            Ins i = rewrite(body.get(k), a -> values.get(a.temp));
            Arg value;
            if (i.op == LOAD && i.a.obj == counter) value = number(index);
            else if (i.op == LOAD && i.a.obj == acc.obj) value = number(0);
            else value = emit(i.op, i.a, i.b);
            values.put(i.c.temp, value);
        }
        return values.get(body.get(body.size() - 1).a.temp);
    }

    private Arg pairs(Arg n, long count) {
        if (imm(n)) {
            long a = count, b = count - 1;
            if (a % 2 == 0) a /= 2;
            else b /= 2;
            return number((int) a * (int) b);
        }
        // 先除后乘。n 为奇数时除的是 n-1，偶数时除的是 n。
        Arg half = emit(DIV, n, number(2));
        Arg odd = emit(MOD, n, number(2));
        return emit(MUL, half, emit(ADD, n, emit(SUB, odd, number(1))));
    }

    private Arg triples(long count) {
        long a = count, b = count - 1, c = count - 2;
        if (a % 2 == 0) a /= 2;
        else b /= 2;
        if (a % 3 == 0) a /= 3;
        else if (b % 3 == 0) b /= 3;
        else c /= 3;
        return number((int) a * (int) b * (int) c);
    }

    // i 从 0 走到 n-1。每 d 个数为一组，商不变，余数从 0 重新开始。
    private Arg periodic(Op op, Arg n, int d) {
        Arg divisor = number(d);
        Arg q = emit(DIV, n, divisor), r = emit(MOD, n, divisor);
        if (op == DIV) {
            Arg groups = emit(MUL, divisor, pairs(q, 0));
            return emit(ADD, groups, emit(MUL, q, r));
        }
        Arg group = number((int) ((long) d * (d - 1) / 2));
        return emit(ADD, emit(MUL, q, group), pairs(r, 0));
    }

    // 把累加式中的每一项分别求和。只有累加器本身的系数恰好为 1 才能替换。
    private boolean sumTerms(Arg n) {
        Map<Integer, Arg> sums = new HashMap<>();
        Map<Integer, Integer> factors = new HashMap<>();
        Set<Integer> indices = new HashSet<>();
        boolean periodic = false;
        for (int k = 0; k < body.size() - 1; k++) {
            Ins i = body.get(k);
            if (!definesTemp(i) || i.c.type != ValueType.INT) return false;
            Arg sum;
            int factor = 0;
            if (i.op == LOAD && scalar(i.a)) {
                if (i.a.obj == counter) {
                    indices.add(i.c.temp);
                    sum = pairs(n, 0);
                } else if (i.a.obj == acc.obj) {
                    sum = number(0);
                    factor = 1;
                } else sum = emit(MUL, n, emit(LOAD, i.a, null));
            } else if ((i.op == MOD || i.op == DIV) && indices.contains(i.a.temp)
                    && imm(i.b) && i.b.value > 0) {
                sum = periodic(i.op, n, i.b.value);
                periodic = true;
            } else if (i.op == ADD || i.op == SUB) {
                Arg a = imm(i.a) ? emit(MUL, i.a, n) : sums.get(i.a.temp);
                Arg b = imm(i.b) ? emit(MUL, i.b, n) : sums.get(i.b.temp);
                if (a == null || b == null) return false;
                sum = emit(i.op, a, b);
                factor = factors.getOrDefault(i.a.temp, 0)
                        + (i.op == ADD ? 1 : -1) * factors.getOrDefault(i.b.temp, 0);
            } else if (i.op == MUL && (imm(i.a) || imm(i.b))) {
                Arg c = imm(i.a) ? i.a : i.b;
                Arg x = imm(i.a) ? i.b : i.a;
                if (!sums.containsKey(x.temp)) return false;
                sum = emit(MUL, sums.get(x.temp), c);
                factor = factors.get(x.temp) * c.value;
            } else return false;
            sums.put(i.c.temp, sum);
            factors.put(i.c.temp, factor);
        }
        int last = body.get(body.size() - 1).a.temp;
        if (!periodic || factors.getOrDefault(last, 0) != 1) return false;
        Arg result = emit(ADD, emit(LOAD, acc, null), sums.get(last));
        out.add(new Ins(STORE, result, null, acc));
        return true;
    }

    boolean run(int first, Arg end, Obj bound) {
        if (body.isEmpty()) return true;
        if (body.size() > 64) return false;
        Ins save = body.get(body.size() - 1);
        if (save.op != STORE || !scalar(save.c) || save.c.type != ValueType.INT
                || save.c.obj == bound || save.c.obj == counter || !temp(save.a)) return false;
        acc = save.c;
        int degree = degree();
        if (degree < 0) {
            if (first != 0 || bound == null || body.stream().noneMatch(i -> i.op == MOD || i.op == DIV)) return false;
            int mark = f.tempCount;
            if (sumTerms(end)) return true;
            f.tempCount = mark;
            return false;
        }
        if (degree == 2 && !imm(end)) return false;
        long count = (long) end.value - first;
        Arg n = imm(end) ? number((int) count) : end;
        Arg x = sample(first);
        Arg delta = emit(MUL, n, x);
        if (degree >= 1) {
            Arg y = sample(first + 1);
            Arg diff = emit(SUB, y, x);
            delta = emit(ADD, delta, emit(MUL, pairs(n, count), diff));
            if (degree == 2) {
                Arg z = sample(first + 2);
                Arg second = emit(SUB, emit(SUB, z, y), diff);
                delta = emit(ADD, delta, emit(MUL, triples(count), second));
            }
        }
        Arg sum = emit(ADD, emit(LOAD, acc, null), delta);
        out.add(new Ins(STORE, sum, null, acc));
        return true;
    }
}
