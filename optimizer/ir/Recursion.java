package optimizer.ir;

import frontend.semantic.ValueType;
import frontend.semantic.symbol.ObjectSymbol;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// 单个自调用后只剩返回、加法或乘法时，复用本次调用的局部空间。
final class Recursion {
    private final Fun f;

    Recursion(Fun f) {
        this.f = f;
    }

    private boolean same(Arg a, Arg b) {
        return temp(a) && temp(b) && a.temp == b.temp;
    }

    private Arg emit(List<Ins> out, Op op, Arg a, Arg b) {
        Arg c = Arg.temp(f.tempCount++, ValueType.INT);
        out.add(new Ins(op, a, b, c));
        return c;
    }

    void run() {
        for (Obj p : f.params) if (p.type != ValueType.INT) return;
        int pos = -1;
        Map<Integer, Obj> loads = new HashMap<>();
        Set<Obj> modified = new HashSet<>();
        for (int k = 0; k < f.code.size(); k++) {
            Ins i = f.code.get(k);
            if (i.op == RETURN && i.a == null) return;
            if (i.op == LOAD) loads.put(i.c.temp, i.a.obj);
            if (i.op == STORE) modified.add(i.c.obj);
            if (i.op != CALL) continue;
            if (pos >= 0 || !i.a.name.equals(f.name)) return;
            pos = k;
        }
        if (pos < 0) return;

        Ins call = f.code.get(pos);
        int end = pos + 1;
        while (end < f.code.size() && f.code.get(end).op != RETURN) {
            Ins i = f.code.get(end);
            if (i.op != LOAD && i.op != ADD && i.op != SUB && i.op != MUL && i.op != NEG) return;
            end++;
        }
        if (end >= f.code.size()) return;
        Ins ret = f.code.get(end);
        boolean tail = end == pos + 1 && same(ret.a, call.c);
        Ins op = f.code.get(end - 1);
        if (!tail) {
            if ((op.op != ADD && op.op != MUL) || op.c.type != ValueType.INT
                    || !same(ret.a, op.c) || same(op.a, call.c) == same(op.b, call.c)) return;
            for (int k = pos + 1; k < end - 1; k++) {
                Ins i = f.code.get(k);
                if (same(i.a, call.c) || same(i.b, call.c)) return;
            }
        }

        List<Ins> out = new ArrayList<>();
        Arg acc = null;
        if (!tail) {
            ObjectSymbol symbol = new ObjectSymbol("_acc", ValueType.INT, 0, false, false, false);
            Obj o = new Obj(symbol, "_acc", ValueType.INT, 1, false, List.of());
            f.locals.add(o);
            acc = Arg.obj(o);
            out.add(new Ins(STORE, Arg.imm(op.op == ADD ? 0 : 1, ValueType.INT), null, acc));
        }
        Arg head = Arg.label("_repeat" + f.name);
        out.add(new Ins(LABEL, head, null, null));
        for (int k = 0; k < f.code.size(); k++) {
            Ins i = f.code.get(k);
            if (k == pos) {
                if (!tail) {
                    out.addAll(f.code.subList(pos + 1, end - 1));
                    Arg term = same(op.a, call.c) ? op.b : op.a;
                    Arg value = emit(out, op.op, emit(out, LOAD, acc, null), term);
                    out.add(new Ins(STORE, value, null, acc));
                }
                // 实参都已保存在临时值中，交换形参也不会读到新值。
                for (int j = 0; j < f.params.size(); j++) {
                    Obj p = f.params.get(j);
                    Arg actual = call.args.get(j);
                    if (temp(actual) && loads.get(actual.temp) == p && !modified.contains(p)) continue;
                    out.add(new Ins(STORE, actual, null, Arg.obj(p)));
                }
                out.add(new Ins(JUMP, head, null, null));
                k = end;
            } else if (!tail && i.op == RETURN) {
                Arg result = emit(out, op.op, emit(out, LOAD, acc, null), i.a);
                out.add(new Ins(RETURN, result, null, null));
            } else out.add(i);
        }
        f.code.clear();
        f.code.addAll(out);
    }
}
