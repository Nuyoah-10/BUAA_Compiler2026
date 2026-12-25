package optimizer.ir;

import frontend.semantic.ValueType;
import frontend.semantic.symbol.ObjectSymbol;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// i 从 0 递增到 n-1。把 (a*i+b) / m 和 % m 共用的商余逐轮更新。
final class Periodic {
    private record Linear(int a, int b) {}
    private record Key(Linear x, int m) {}
    private static final class State {
        Arg remainder, quotient;
    }

    private final Fun f;
    private final List<Ins> once;
    private final List<Ins> body;
    private final Map<Integer, Linear> linear = new HashMap<>();
    private final Map<Key, State> states = new LinkedHashMap<>();

    Periodic(Fun f, List<Ins> once, List<Ins> body) {
        this.f = f;
        this.once = once;
        this.body = body;
    }

    private Arg num(int x) {
        return Arg.imm(x, ValueType.INT);
    }

    private Arg init(int value) {
        String name = "_period" + f.locals.size();
        ObjectSymbol symbol = new ObjectSymbol(name, ValueType.INT, 0, false, false, false);
        Obj o = new Obj(symbol, name, ValueType.INT, 1, false, List.of());
        f.locals.add(o);
        once.add(new Ins(STORE, num(value), null, Arg.obj(o)));
        return Arg.obj(o);
    }

    private Arg emit(Op op, Arg a, Arg b) {
        Arg t = Arg.temp(f.tempCount++, ValueType.INT);
        body.add(new Ins(op, a, b, t));
        return t;
    }

    private Linear value(Arg a) {
        if (imm(a) && a.value >= 0) return new Linear(0, a.value);
        return temp(a) ? linear.get(a.temp) : null;
    }

    private void update(Key key, State state) {
        int step = key.x.a % key.m;
        Arg done = Arg.label("_wrap" + f.name + "_" + f.tempCount);
        Arg next = emit(ADD, emit(LOAD, state.remainder, null), num(step));
        body.add(new Ins(STORE, next, null, state.remainder));
        if (state.quotient != null && key.x.a >= key.m) {
            Arg q = emit(ADD, emit(LOAD, state.quotient, null), num(key.x.a / key.m));
            body.add(new Ins(STORE, q, null, state.quotient));
        }
        Arg keep = emit(step == 1 ? NE : LT, next, num(key.m));
        body.add(new Ins(BRANCH, keep, done, null));
        Arg rest = step == 1 ? num(0) : emit(SUB, next, num(key.m));
        body.add(new Ins(STORE, rest, null, state.remainder));
        if (state.quotient != null) {
            Arg q = emit(ADD, emit(LOAD, state.quotient, null), num(1));
            body.add(new Ins(STORE, q, null, state.quotient));
        }
        body.add(new Ins(LABEL, done, null, null));
    }

    void run(Obj counter, Arg bound) {
        long last = imm(bound) ? (long) bound.value - 1 : Integer.MAX_VALUE - 1L;
        if (last < 12 || body.size() > 256) return;
        for (int k = 0; k < body.size(); k++) {
            Ins i = body.get(k);
            if (i.op == STORE && i.c.obj == counter) break;
            if (!definesTemp(i) || i.c.type != ValueType.INT) continue;
            if (i.op == LOAD && i.a.obj == counter) linear.put(i.c.temp, new Linear(1, 0));
            Linear x = value(i.a), y = value(i.b);
            if (x == null || y == null) continue;
            if (i.op == ADD || i.op == MUL && (x.a == 0 || y.a == 0)) {
                long a = i.op == ADD ? (long) x.a + y.a : (long) x.a * y.b + (long) x.b * y.a;
                long b = i.op == ADD ? (long) x.b + y.b : (long) x.b * y.b;
                // 不能越过 int 回绕点，否则递推余数不再等价。
                if (a <= Integer.MAX_VALUE && a * last + b <= Integer.MAX_VALUE)
                    linear.put(i.c.temp, new Linear((int) a, (int) b));
            }
            if (i.op != MOD && i.op != DIV || !imm(i.b) || i.b.value < 2 || x.a == 0) continue;
            int m = i.b.value;
            if (last * x.a + x.b < m) {
                body.set(k, new Ins(CAST, i.op == MOD ? i.a : num(0), null, i.c));
                continue;
            }
            if (Integer.bitCount(m) == 1 || x.a % m == 0 || m - 1L + x.a % m > Integer.MAX_VALUE) continue;
            Key key = new Key(x, m);
            if (!states.containsKey(key) && states.size() >= 4) continue;
            State state = states.computeIfAbsent(key, t -> new State());
            if (state.remainder == null) state.remainder = init(x.b % m);
            if (i.op == DIV && state.quotient == null) state.quotient = init(x.b / m);
            body.set(k, new Ins(LOAD, i.op == MOD ? state.remainder : state.quotient, null, i.c));
        }
        states.forEach(this::update);
    }
}
