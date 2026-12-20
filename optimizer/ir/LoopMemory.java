package optimizer.ir;

import frontend.semantic.ValueType;
import frontend.semantic.symbol.ObjectSymbol;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// 识别循环内地址不变的数组元素。先证明不会经另一个地址改写，再把读写移到循环两端。
final class LoopMemory {
    private final Map<Integer, Obj> base = new HashMap<>();
    private final Map<Integer, Object> keys = new HashMap<>();

    Object key(Arg a) {
        if (a == null) return "_";
        if (imm(a)) return a.value;
        if (a.obj != null) return a.obj;
        return keys.getOrDefault(a.temp, a);
    }

    private void remember(Ins i) {
        if (i.op == ADDRESS) base.put(i.c.temp, i.a.obj);
        if (i.op == INDEX) base.put(i.c.temp, base.get(i.a.temp));
    }

    private boolean disjoint(Obj a, Obj b) {
        if (a == null || b == null || a == b) return false;
        if (!a.symbol.isParam() && !b.symbol.isParam()) return true;
        return !a.global && !a.symbol.isParam() || !b.global && !b.symbol.isParam();
    }

    private boolean fixed(Arg a) {
        return temp(a) && keys.containsKey(a.temp) && base.get(a.temp) != null;
    }

    void collect(List<Ins> once) {
        for (Ins i : once) {
            if (!definesTemp(i)) continue;
            remember(i);
            if (i.op == CALL) keys.put(i.c.temp, i.c);
            else keys.put(i.c.temp, List.of(i.op, i.c.type, key(i.a), key(i.b)));
        }
    }

    void run(Fun f, List<Ins> once, List<Ins> body, List<Ins> after, Set<Integer> variant) {
        collect(once);
        Arg address = null;
        for (Ins i : body) {
            if (i.op == SYSTEM || i.op == CALL || i.op == ZERO) return;
            remember(i);
            if (i.op != STORE || scalar(i.c)) continue;
            if (!fixed(i.c) || i.c.type != ValueType.INT) return;
            if (address != null && !key(i.c).equals(key(address))) return;
            address = i.c;
        }
        boolean read = false, written = false;
        for (Ins i : body) {
            if (i.op == STORE && !scalar(i.c)) written = true;
            if (i.op != LOAD || !temp(i.a) || address == null) continue;
            if (key(i.a).equals(key(address))) {
                if (!written) read = true;
            } else if (!disjoint(base.get(i.a.temp), base.get(address.temp))) return;
        }
        Arg slot = null;
        if (address != null) {
            String name = "_elem" + address.temp;
            ObjectSymbol symbol = new ObjectSymbol(name, ValueType.INT, 0, false, false, false);
            Obj obj = new Obj(symbol, name, ValueType.INT, 1, false, List.of());
            f.locals.add(obj);
            slot = Arg.obj(obj);
            if (read) {
                Arg t = Arg.temp(f.tempCount++, ValueType.INT);
                once.add(new Ins(LOAD, address, null, t));
                once.add(new Ins(STORE, t, null, slot));
            }
            Arg last = Arg.temp(f.tempCount++, ValueType.INT);
            after.add(new Ins(LOAD, slot, null, last));
            after.add(new Ins(STORE, last, null, address));
        }
        ListIterator<Ins> it = body.listIterator();
        while (it.hasNext()) {
            Ins i = it.next();
            if (i.op == STORE && !scalar(i.c)) it.set(new Ins(STORE, i.a, null, slot));
            if (i.op != LOAD || !fixed(i.a)) continue;
            if (address != null && key(i.a).equals(key(address))) it.set(new Ins(LOAD, slot, null, i.c));
            else {
                it.remove();
                variant.remove(i.c.temp);
                once.add(i);
            }
        }
    }
}
