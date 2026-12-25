package optimizer.ir;

import frontend.semantic.ValueType;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// 原始 IR 的临时值各有一个定义，局部对象则可能反复写入。
public final class ScalarPass {
    static final Set<Op> COMPUTE = EnumSet.of(ADD, SUB, MUL, DIV, MOD,
            NEG, NOT, CAST, LT, LE, GT, GE, EQ, NE);
    private final Map<Integer, Arg> copies = new HashMap<>();
    private final Map<Obj, Arg> known = new HashMap<>();
    private final Map<List<?>, Arg> values = new HashMap<>();
    private final Map<Object, Arg> memory = new HashMap<>();
    private final Map<Integer, Ins> sums = new HashMap<>();
    private final Map<Integer, Ins> products = new HashMap<>();
    private final Set<String> pure;

    public ScalarPass(Set<String> pure) {
        this.pure = pure;
    }

    private static boolean is(Arg a, int n) {
        return imm(a) && a.value == n;
    }

    private static boolean same(Arg a, Arg b) {
        return temp(a) && temp(b) && a.temp == b.temp;
    }

    static Integer compute(Op op, int x, int y) {
        switch (op) {
            case CAST: return x;
            case NEG: return -x;
            case NOT: return x == 0 ? 1 : 0;
            case ADD: return x + y;
            case SUB: return x - y;
            case MUL: return x * y;
            case DIV:
            case MOD:
                if (y == 0 || (x == Integer.MIN_VALUE && y == -1)) return null;
                return op == DIV ? x / y : x % y;
            case LT: return x < y ? 1 : 0;
            case LE: return x <= y ? 1 : 0;
            case GT: return x > y ? 1 : 0;
            case GE: return x >= y ? 1 : 0;
            case EQ: return x == y ? 1 : 0;
            case NE: return x != y ? 1 : 0;
            default: return null;
        }
    }

    private Arg simplify(Ins i) {
        Arg a = i.a, b = i.b;
        if (imm(a) && (b == null || imm(b))) {
            Integer result = compute(i.op, a.value, b == null ? 0 : b.value);
            if (result != null) return Arg.imm(result, i.c.type);
        }
        if (same(a, b)) {
            if (i.op == EQ || i.op == LE || i.op == GE) return Arg.imm(1, i.c.type);
            if (i.op == NE || i.op == LT || i.op == GT) return Arg.imm(0, i.c.type);
        }
        if (i.c.type == ValueType.INT && temp(a) && (i.op == ADD || i.op == SUB)) {
            Ins prev = sums.get(a.temp);
            if (prev != null && prev.op != i.op) {
                if (same(prev.b, b)) return prev.a;
                if (prev.op == ADD && same(prev.a, b)) return prev.b;
            }
        }
        switch (i.op) {
            case CAST: return a;
            case ADD:
                if (is(a, 0)) return b;
                if (is(b, 0)) return a;
                break;
            case SUB:
                if (is(b, 0)) return a;
                if (same(a, b)) return Arg.imm(0, i.c.type);
                break;
            case MUL:
                if (is(a, 0) || is(b, 0)) return Arg.imm(0, i.c.type);
                if (is(a, 1)) return b;
                if (is(b, 1)) return a;
                break;
            case DIV:
                if (is(b, 1)) return a;
                break;
            case MOD:
                if (is(b, 1)) return Arg.imm(0, i.c.type);
                break;
            default: break;
        }
        return null;
    }

    // 不用临时值的 Java 对象地址作键。每个函数内 temp 编号唯一。
    private static Object key(Arg a) {
        if (temp(a)) return a.temp;
        if (imm(a)) return List.of(a.type, a.value);
        return a.obj;
    }

    static List<?> expression(Ins i, Op op) {
        List<Object> args = new ArrayList<>();
        args.add(op);
        args.add(i.c.type);
        if (op == CALL) {
            args.add(i.a.name);
            for (Arg a : i.args) args.add(key(a));
        } else {
            Arg a = i.a, b = i.b;
            if ((op == ADD || op == MUL || op == EQ || op == NE)
                    && (imm(a) && temp(b) || temp(a) && temp(b) && a.temp > b.temp)) {
                a = i.b;
                b = i.a;
            }
            args.add(key(a));
            if (b != null) args.add(key(b));
        }
        return args;
    }

    // x*a + x*b，两个系数都是常量时可直接合并。只在 int 上做重结合。
    private Ins factor(Ins i) {
        if ((i.op != ADD && i.op != SUB) || i.c.type != ValueType.INT
                || !temp(i.a) || !temp(i.b)) return i;
        Ins x = products.get(i.a.temp), y = products.get(i.b.temp);
        Arg a = x == null ? i.a : x.a, b = y == null ? i.b : y.a;
        if (!same(a, b) || (x == null && y == null)) return i;
        int left = x == null ? 1 : x.b.value, right = y == null ? 1 : y.b.value;
        int coeff = i.op == ADD ? left + right : left - right;
        return new Ins(MUL, a, Arg.imm(coeff, ValueType.INT), i.c);
    }

    private void resetBlock() {
        values.clear();
        known.clear();
        products.clear();
        sums.clear();
        memory.clear();
    }

    // 若取余写在除法前面，把同一个基本块内对应的常量除法移到取余前。
    public static boolean shareDivision(Fun f) {
        Map<List<?>, Integer> positions = new HashMap<>();
        boolean changed = false;
        for (int k = 0; k < f.code.size(); k++) {
            Ins i = f.code.get(k);
            if (i.op == LABEL || i.op == BRANCH || i.op == JUMP || i.op == RETURN) positions.clear();
            if ((i.op != MOD && i.op != DIV) || !imm(i.b) || i.b.value < 2 || i.c.type != ValueType.INT) continue;
            List<?> key = expression(i, DIV);
            if (i.op == MOD) positions.putIfAbsent(key, k);
            else if (positions.containsKey(key)) {
                int pos = positions.remove(key);
                f.code.remove(k);
                f.code.add(pos, i);
                positions.replaceAll((other, v) -> v >= pos ? v + 1 : v);
                changed = true;
            }
        }
        return changed;
    }

    public boolean run(Fun f) {
        copies.clear();
        resetBlock();
        List<Ins> out = new ArrayList<>();
        boolean changed = false;
        for (Ins original : f.code) {
            Ins i = rewrite(original, a -> copies.getOrDefault(a.temp, a));
            if (i.op == LABEL || i.op == BRANCH || i.op == JUMP || i.op == RETURN) {
                resetBlock();
            }
            if (i.op == BRANCH && imm(i.a)) {
                if (i.a.value != 0) out.add(new Ins(JUMP, i.b, null, null));
                changed = true;
                continue;
            }
            Arg alias = null;
            if (i.op == ZERO || i.op == SYSTEM && i.a.value == 8 || i.op == CALL && !pure.contains(i.a.name)) {
                memory.clear();
            }
            if (i.op == STORE && scalar(i.c)) {
                if (imm(i.a)) known.put(i.c.obj, Arg.imm(i.a.value, i.c.type));
                else if (i.a.type == i.c.type) known.put(i.c.obj, i.a);
                else known.remove(i.c.obj);
            } else if (i.op == LOAD && scalar(i.a)) {
                alias = known.putIfAbsent(i.a.obj, i.c);
            } else if (i.op == STORE) {
                // 两个数组形参可能指向同一片内存。
                memory.clear();
                if (i.a.type == i.c.type) memory.put(key(i.c), i.a);
            } else if (i.op == LOAD) {
                alias = memory.putIfAbsent(key(i.a), i.c);
            } else if (definesTemp(i) && (COMPUTE.contains(i.op) || i.op == ADDRESS
                    || i.op == INDEX || i.op == CALL && pure.contains(i.a.name))) {
                if ((i.op == ADD || i.op == SUB) && temp(i.a) && imm(i.b) && i.c.type == ValueType.INT) {
                    Ins prev = sums.get(i.a.temp);
                    if (prev != null && imm(prev.b)) {
                        int x = prev.op == ADD ? prev.b.value : -prev.b.value;
                        int y = i.op == ADD ? i.b.value : -i.b.value;
                        i = new Ins(ADD, prev.a, Arg.imm(x + y, ValueType.INT), i.c);
                    }
                }
                i = factor(i);
                if (COMPUTE.contains(i.op)) alias = simplify(i);
                // 已知同一对操作数的商时，直接用 x - q*d 求余。
                if (i.op == MOD && alias == null && imm(i.b) && i.b.value != 0 && i.b.value != -1
                        && i.c.type == ValueType.INT) {
                    Arg quotient = values.get(expression(i, DIV));
                    if (quotient != null) {
                        Arg product = Arg.temp(f.tempCount++, ValueType.INT);
                        out.add(new Ins(MUL, quotient, i.b, product));
                        i = new Ins(SUB, i.a, product, i.c);
                    }
                }
                if (alias == null || alias.type != i.c.type) {
                    alias = values.putIfAbsent(expression(i, i.op), i.c);
                }
                if ((i.op == ADD || i.op == SUB) && i.c.type == ValueType.INT) sums.put(i.c.temp, i);
                if (i.op == MUL && i.c.type == ValueType.INT && (imm(i.a) || imm(i.b))) {
                    products.put(i.c.temp, imm(i.b) ? i : new Ins(MUL, i.b, i.a, i.c));
                }
            }
            if (alias != null && alias.type == i.c.type) {
                copies.put(i.c.temp, alias);
                changed = true;
                continue;
            }
            out.add(i);
            changed |= i != original;
        }
        if (changed) {
            // 循环旋转以后，文本中的使用位置也可能排在定义前面。
            out.replaceAll(i -> rewrite(i, a -> copies.getOrDefault(a.temp, a)));
            f.code.clear();
            f.code.addAll(out);
        }
        return eliminate(f) || changed;
    }

    // 展开后的指针形如 p+4、p+8。把字节偏移交给后端合并进 lw、sw。
    public static void foldOffsets(Fun f) {
        Map<Integer, Ins> offsets = new HashMap<>();
        List<Ins> code = new ArrayList<>();
        for (Ins i : f.code) {
            if (i.op == LABEL) offsets.clear();
            if (i.op == ADD && i.c.type == ValueType.INT && temp(i.a) && imm(i.b)
                    && i.b.value % 4 == 0 && (short) i.b.value == i.b.value) offsets.put(i.c.temp, i);
            Arg address = i.op == LOAD ? i.a : i.op == STORE ? i.c : null;
            Ins add = temp(address) ? offsets.get(address.temp) : null;
            if (add != null) {
                Arg ptr = Arg.temp(f.tempCount++, ValueType.INT);
                code.add(new Ins(INDEX, add.a, Arg.imm(add.b.value / 4, ValueType.INT), ptr));
                i = i.op == LOAD ? new Ins(LOAD, ptr, null, i.c) : new Ins(STORE, i.a, null, ptr);
            }
            code.add(i);
        }
        if (code.size() != f.code.size()) {
            f.code.clear();
            f.code.addAll(code);
            eliminate(f);
        }
    }

    private static boolean removable(Ins i) {
        if (i.op == STORE) return scalar(i.c);
        if (i.op == LOAD || i.op == ADDRESS || i.op == INDEX) return true;
        if (i.op == DIV || i.op == MOD) return imm(i.b) && i.b.value > 0;
        return COMPUTE.contains(i.op);
    }

    private static boolean eliminate(Fun f) {
        Flow cfg = new Flow(f);
        Set<Flow.Block> reachable = new HashSet<>();
        Deque<Flow.Block> queue = new ArrayDeque<>();
        if (!cfg.blocks.isEmpty()) queue.add(cfg.blocks.get(0));
        while (!queue.isEmpty()) {
            Flow.Block b = queue.remove();
            if (reachable.add(b)) queue.addAll(b.next);
        }
        BitSet deleted = new BitSet();
        Set<String> targets = new HashSet<>();
        for (Ins i : f.code) {
            if (i.op == JUMP) targets.add(i.a.name);
            if (i.op == BRANCH) targets.add(i.b.name);
        }
        for (Flow.Block b : cfg.blocks) {
            if (!reachable.contains(b)) {
                deleted.set(b.start, b.end);
                continue;
            }
            BitSet live = (BitSet) b.out.clone();
            for (int k = b.end - 1; k >= b.start; k--) {
                Ins i = f.code.get(k);
                if (i.op == LABEL && !targets.contains(i.a.name)) {
                    deleted.set(k);
                    continue;
                }
                int d = cfg.def(i);
                if (d >= 0 && !live.get(d) && removable(i)) {
                    deleted.set(k);
                    continue;
                }
                if (d >= 0) live.clear(d);
                cfg.addUses(live, i);
            }
        }
        if (deleted.isEmpty()) return false;
        int write = 0;
        for (int k = 0; k < f.code.size(); k++) {
            if (!deleted.get(k)) f.code.set(write++, f.code.get(k));
        }
        f.code.subList(write, f.code.size()).clear();
        return true;
    }
}
