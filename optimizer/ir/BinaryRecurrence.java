package optimizer.ir;

import frontend.semantic.ValueType;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// 证明二分递推在 0 <= x < m、n >= 0 时等价于 x * n % m。
// 分别检查 0、1、其余偶数、其余奇数四条路径，仅允许能在整类输入上判定的条件。
public final class BinaryRecurrence {
    private enum Index { N, HALF, EVEN_PART }

    // 表示 a*x + b*f(x, n/2) 与当前值模 m 同余，同时记录实际值的上界。
    private record Term(int a, int b, int max) {
        Term add(Term y) {
            if (max > Integer.MAX_VALUE - y.max || a > 1 - y.a || b > 2 - y.b) return null;
            return new Term(a + y.a, b + y.b, max + y.max);
        }
    }

    private final Fun f;
    private final Map<String, Integer> labels = new HashMap<>();
    private int modulus;

    public BinaryRecurrence(Fun f) {
        this.f = f;
    }

    public int modulus() {
        if (f.params.size() != 2 || f.type != ValueType.INT || f.code.size() > 96) return 0;
        for (Obj p : f.params) if (p.type != ValueType.INT) return 0;
        boolean recursive = false;
        for (int k = 0; k < f.code.size(); k++) {
            Ins i = f.code.get(k);
            if (i.op == LABEL) labels.put(i.a.name, k);
            if (i.op == CALL && i.a.name.equals(f.name)) recursive = true;
            if (i.op == MOD && imm(i.b) && i.b.value > 2) modulus = i.b.value;
        }
        if (!recursive || modulus == 0 || modulus > (1 << 30)) return 0;
        for (int n = 0; n <= 3; n++) if (!verify(n)) return 0;
        return modulus;
    }

    private Object read(Arg a, Object[] values) {
        if (imm(a)) return a.value;
        return temp(a) ? values[a.temp] : null;
    }

    private boolean verify(int n) {
        Object[] values = new Object[f.tempCount];
        int x = modulus - 1;
        for (int pc = 0; pc < f.code.size(); pc++) {
            Ins i = f.code.get(pc);
            if (i.op == LABEL) continue;
            Object a = read(i.a, values), b = read(i.b, values);
            if (i.op == JUMP || i.op == BRANCH) {
                if (i.op == BRANCH) {
                    if (a == Index.N) a = n;
                    if (!(a instanceof Integer test)) return false;
                    if (test == 0) continue;
                }
                int target = labels.get(i.op == JUMP ? i.a.name : i.b.name);
                if (target <= pc) return false;
                pc = target;
                continue;
            }
            if (i.op == RETURN) {
                if (n == 0) return Integer.valueOf(0).equals(a);
                return a instanceof Term t && t.max < modulus && t.a == n % 2
                        && (n == 1 || t.b == 2);
            }
            if (!definesTemp(i) || i.c.type != ValueType.INT) return false;
            Object result = null;
            if (i.op == LOAD && i.a.obj == f.params.get(0)) result = new Term(1, 0, x);
            else if (i.op == LOAD && i.a.obj == f.params.get(1)) result = Index.N;
            else if (i.op == CALL && n > 0 && i.a.name.equals(f.name)
                    && read(i.args.get(0), values) instanceof Term t
                    && t.a == 1 && t.b == 0 && t.max < modulus
                    && read(i.args.get(1), values) == Index.HALF) result = new Term(0, 1, x);
            else if (i.op == DIV && a == Index.N && Integer.valueOf(2).equals(b)) result = Index.HALF;
            else if (i.op == MUL && a == Index.HALF && Integer.valueOf(2).equals(b)) result = Index.EVEN_PART;
            else if (i.op == SUB && a == Index.N && b == Index.EVEN_PART) result = n % 2;
            else if (i.op == MOD && a == Index.N && Integer.valueOf(2).equals(b)) result = n % 2;
            else if (i.op == MOD && a instanceof Term t && Integer.valueOf(modulus).equals(b)) {
                result = new Term(t.a, t.b, x);
            } else if (i.op == ADD && a instanceof Term u && b instanceof Term v) result = u.add(v);
            else if (i.op == MUL && a instanceof Term u && Integer.valueOf(2).equals(b)) result = u.add(u);
            else if (i.op == EQ || i.op == NE || i.op == LT || i.op == LE || i.op == GE || i.op == GT) {
                if (a == Index.N && b instanceof Integer c && (c == 0 || c == 1)) a = n;
                if (a instanceof Integer l && b instanceof Integer r) result = ScalarPass.compute(i.op, l, r);
            }
            if (result == null) return false;
            values[i.c.temp] = result;
        }
        return false;
    }
}
