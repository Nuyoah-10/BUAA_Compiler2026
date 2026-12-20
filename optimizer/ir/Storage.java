package optimizer.ir;

import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

public final class Storage {
    private Storage() {}

    // 从未赋值的形参在所有路径上相同，只在入口读取一次。
    public static void promoteParameters(Fun f) {
        Set<Obj> fixed = new HashSet<>(f.params);
        for (Ins i : f.code) if (i.op == STORE) fixed.remove(i.c.obj);
        if (fixed.isEmpty()) return;
        Map<Obj, Arg> first = new LinkedHashMap<>();
        Map<Integer, Arg> alias = new HashMap<>();
        List<Ins> code = new ArrayList<>();
        for (Ins i : f.code) {
            if ((i.op == LOAD || i.op == ADDRESS) && fixed.contains(i.a.obj)) {
                first.putIfAbsent(i.a.obj, i.c);
                alias.put(i.c.temp, first.get(i.a.obj));
            } else code.add(i);
        }
        f.code.clear();
        first.forEach((p, value) -> f.code.add(new Ins(p.isArray() ? ADDRESS : LOAD,
                Arg.obj(p), null, value)));
        for (Ins i : code) f.code.add(rewrite(i, a -> alias.getOrDefault(a.temp, a)));
    }

    // 只有每一次访问都能还原成固定元素，且未暴露地址的局部数组，才可以拆开。
    public static boolean splitArrays(Fun f) {
        Set<Obj> arrays = new LinkedHashSet<>();
        for (Obj o : f.locals) {
            if (o.isArray() && !o.symbol.isParam() && o.count > 0 && o.count <= 32) arrays.add(o);
        }
        if (arrays.isEmpty()) return false;
        Map<Integer, Obj> owner = new HashMap<>();
        Map<Integer, Integer> index = new HashMap<>();
        for (Ins i : f.code) {
            if (i.op == ADDRESS && arrays.contains(i.a.obj)) owner.put(i.c.temp, i.a.obj);
        }
        for (Ins i : f.code) {
            if (i.op != INDEX || !temp(i.a)) continue;
            Obj o = owner.get(i.a.temp);
            if (o == null) continue;
            if (!imm(i.b) || i.b.value < 0 || i.b.value >= o.count) arrays.remove(o);
            else {
                owner.put(i.c.temp, o);
                index.put(i.c.temp, i.b.value);
            }
        }
        for (Ins i : f.code) {
            for (Arg arg : i.args) if (temp(arg)) arrays.remove(owner.get(arg.temp));
            if (temp(i.b)) arrays.remove(owner.get(i.b.temp));
            if (i.op == STORE && temp(i.c) && !index.containsKey(i.c.temp))
                arrays.remove(owner.get(i.c.temp));
            if (!temp(i.a)) continue;
            Obj o = owner.get(i.a.temp);
            if (o == null) continue;
            Integer n = index.get(i.a.temp);
            if (i.op == INDEX && n == null) continue;
            if (i.op == LOAD && n != null) continue;
            if (i.op == ZERO && n != null && imm(i.b) && i.b.value <= o.count - n) continue;
            arrays.remove(o);
        }
        if (arrays.isEmpty()) return false;

        Map<Obj, List<Arg>> slots = new HashMap<>();
        f.locals.removeAll(arrays);
        for (Obj o : arrays) {
            List<Arg> elements = new ArrayList<>();
            for (int n = 0; n < o.count; n++) {
                Obj v = new Obj(o.symbol, o.name + "_" + n, o.elementType(), 1, false, List.of());
                elements.add(Arg.obj(v));
                f.locals.add(v);
            }
            slots.put(o, elements);
        }
        List<Ins> out = new ArrayList<>();
        for (Ins i : f.code) {
            if (definesTemp(i) && arrays.contains(owner.get(i.c.temp))) continue;
            Arg address = i.op == STORE ? i.c : i.a;
            Obj o = temp(address) ? owner.get(address.temp) : null;
            if (!arrays.contains(o)) {
                out.add(i);
                continue;
            }
            int n = index.get(address.temp);
            List<Arg> elements = slots.get(o);
            if (i.op == LOAD) out.add(new Ins(LOAD, elements.get(n), null, i.c));
            else if (i.op == STORE) out.add(new Ins(STORE, i.a, null, elements.get(n)));
            else if (i.op == ZERO) {
                for (int j = n; j < n + i.b.value; j++)
                    out.add(new Ins(STORE, Arg.imm(0, o.elementType()), null, elements.get(j)));
            } else throw new IllegalStateException("Unexpected array use: " + i.op);
        }
        f.code.clear();
        f.code.addAll(out);
        return true;
    }
}
