package optimizer.ir;

import frontend.semantic.ValueType;
import frontend.semantic.symbol.ObjectSymbol;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;

// 实参在 CALL 前已经求值。每个内联点独立分配局部对象、标签和临时值。
final class Inliner {
    private int id;

    void run(Fun caller, Map<String, Fun> functions) {
        List<Ins> out = new ArrayList<>();
        int limit = 1200;
        for (Ins i : caller.code) {
            Fun target = i.op == CALL ? functions.get(i.a.name) : null;
            if (target == null || target == caller || target.code.size() > limit || !small(target)) {
                out.add(i);
                continue;
            }
            expand(caller, target, i, out);
            limit -= target.code.size();
        }
        caller.code.clear();
        caller.code.addAll(out);
    }

    private boolean small(Fun f) {
        if (f.code.isEmpty() || f.code.size() > 32) return false;
        for (Obj o : f.locals) if (o.isArray() && !o.symbol.isParam()) return false;
        for (Ins i : f.code) {
            if (i.op == CALL || i.op == RETURN && i.a == null && f.type != ValueType.VOID) return false;
        }
        return f.code.get(f.code.size() - 1).op == RETURN;
    }

    private Arg local(Fun f, String name, ValueType type) {
        ObjectSymbol symbol = new ObjectSymbol(name, type, 0, false, false, false);
        Obj obj = new Obj(symbol, name, type, 1, false, List.of());
        f.locals.add(obj);
        return Arg.obj(obj);
    }

    private Arg rename(Arg a, Map<Obj, Arg> objects, Map<Integer, Arg> temps, String prefix) {
        if (a == null) return null;
        if (a.kind == ArgKind.OBJ) return objects.getOrDefault(a.obj, a);
        if (a.kind == ArgKind.TEMP) return temps.get(a.temp);
        if (a.kind == ArgKind.LABEL) return Arg.label(prefix + a.name);
        return a;
    }

    private void expand(Fun f, Fun callee, Ins call, List<Ins> out) {
        String prefix = "_inline" + id++ + "_";
        Map<Obj, Arg> objects = new HashMap<>();
        Map<Integer, Arg> temps = new HashMap<>();
        Set<Obj> fixed = new HashSet<>(callee.params);
        for (Ins i : callee.code) if (i.op == STORE) fixed.remove(i.c.obj);
        for (int j = 0; j < callee.params.size(); j++) {
            Obj p = callee.params.get(j);
            if (call.args.get(j).type != p.type) fixed.remove(p);
        }
        for (Obj o : callee.locals) {
            if (!o.isArray() && !fixed.contains(o)) objects.put(o, local(f, prefix + o.name, o.type));
        }
        for (int j = 0; j < callee.params.size(); j++) {
            Obj p = callee.params.get(j);
            if (p.isArray() || fixed.contains(p)) objects.put(p, call.args.get(j));
            else out.add(new Ins(STORE, call.args.get(j), null, objects.get(p)));
        }

        int returns = 0;
        for (Ins i : callee.code) {
            if (i.op == RETURN) returns++;
            if (!Flow.definesTemp(i)) continue;
            if ((i.op == ADDRESS || i.op == LOAD) && fixed.contains(i.a.obj)) {
                temps.put(i.c.temp, objects.get(i.a.obj));
            } else temps.put(i.c.temp, Arg.temp(f.tempCount++, i.c.type));
        }
        Arg end = Arg.label(prefix + "end");
        Arg result = returns > 1 && call.c != null ? local(f, prefix + "ret", callee.type) : null;
        for (int k = 0; k < callee.code.size(); k++) {
            Ins i = callee.code.get(k);
            if ((i.op == ADDRESS || i.op == LOAD) && fixed.contains(i.a.obj)) continue;
            Arg a = rename(i.a, objects, temps, prefix);
            if (i.op == RETURN) {
                if (result != null) out.add(new Ins(STORE, a, null, result));
                else if (call.c != null) out.add(new Ins(CAST, a, null, call.c));
                if (k + 1 < callee.code.size()) out.add(new Ins(JUMP, end, null, null));
                continue;
            }
            List<Arg> args = new ArrayList<>();
            // SYSTEM 的字符串标签属于整个模块，不能改名。
            for (Arg arg : i.args) args.add(Flow.temp(arg) ? temps.get(arg.temp) : arg);
            out.add(new Ins(i.op, a, rename(i.b, objects, temps, prefix),
                    rename(i.c, objects, temps, prefix), args));
        }
        if (returns > 1) out.add(new Ins(LABEL, end, null, null));
        if (result != null) out.add(new Ins(LOAD, result, null, call.c));
    }
}
