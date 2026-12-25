package optimizer.ir;

import midend.ir.IrModule;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;

// 只有被调函数不会观察中间写入时，才能把全局标量暂存在当前函数的局部对象里。
final class GlobalScalars {
    private final Map<String, Set<Obj>> reads = new HashMap<>(), writes = new HashMap<>();

    void run(IrModule m) {
        for (Fun f : m.funcs) {
            Set<Obj> r = new HashSet<>(), w = new HashSet<>();
            for (Ins i : f.code) {
                if (i.op == LOAD && global(i.a)) r.add(i.a.obj);
                if (i.op == STORE && global(i.c)) w.add(i.c.obj);
            }
            reads.put(f.name, r);
            writes.put(f.name, w);
        }
        boolean changed;
        do {
            changed = false;
            for (Fun f : m.funcs) {
                for (Ins i : f.code) {
                    if (i.op != CALL) continue;
                    changed |= reads.get(f.name).addAll(reads.get(i.a.name));
                    changed |= writes.get(f.name).addAll(writes.get(i.a.name));
                }
            }
        } while (changed);
        for (Fun f : m.funcs) promote(f);
    }

    private boolean global(Arg a) {
        return a.obj != null && a.obj.global && !a.obj.isArray();
    }

    private void promote(Fun f) {
        Set<Obj> observed = new HashSet<>(), modified = new HashSet<>(), dirty = new HashSet<>();
        Set<String> labels = new HashSet<>();
        Map<Obj, Integer> accesses = new LinkedHashMap<>();
        boolean loop = false;
        for (Ins i : f.code) {
            if (i.op == LABEL) labels.add(i.a.name);
            if (i.op == JUMP && labels.contains(i.a.name)) loop = true;
            if (i.op == CALL) {
                observed.addAll(reads.get(i.a.name));
                modified.addAll(writes.get(i.a.name));
            }
            if (i.op == LOAD && global(i.a)) accesses.merge(i.a.obj, 1, Integer::sum);
            if (i.op == STORE && global(i.c)) {
                accesses.merge(i.c.obj, 1, Integer::sum);
                dirty.add(i.c.obj);
            }
        }
        Map<Obj, Arg> slots = new LinkedHashMap<>();
        List<Ins> out = new ArrayList<>();
        for (Obj o : accesses.keySet()) {
            if (modified.contains(o) || dirty.contains(o) && observed.contains(o)) continue;
            if (!loop && accesses.get(o) <= (dirty.contains(o) ? 2 : 1)) continue;
            Obj slot = new Obj(o.symbol, "_local" + o.name, o.type, 1, false, List.of());
            f.locals.add(slot);
            slots.put(o, Arg.obj(slot));
            Arg t = Arg.temp(f.tempCount++, o.type);
            out.add(new Ins(LOAD, Arg.obj(o), null, t));
            out.add(new Ins(STORE, t, null, Arg.obj(slot)));
        }
        if (slots.isEmpty()) return;
        for (Ins i : f.code) {
            if (i.op == RETURN) {
                for (Obj o : slots.keySet()) {
                    if (!dirty.contains(o)) continue;
                    Arg t = Arg.temp(f.tempCount++, o.type);
                    out.add(new Ins(LOAD, slots.get(o), null, t));
                    out.add(new Ins(STORE, t, null, Arg.obj(o)));
                }
            }
            if (i.op == LOAD && slots.containsKey(i.a.obj)) out.add(new Ins(LOAD, slots.get(i.a.obj), null, i.c));
            else if (i.op == STORE && slots.containsKey(i.c.obj)) out.add(new Ins(STORE, i.a, null, slots.get(i.c.obj)));
            else out.add(i);
        }
        f.code.clear();
        f.code.addAll(out);
    }
}
