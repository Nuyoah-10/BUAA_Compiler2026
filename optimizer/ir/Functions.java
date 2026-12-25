package optimizer.ir;

import frontend.semantic.ValueType;
import midend.ir.IrModule;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// 在原始四元式上内联小函数，再从 main 追踪可达函数及全局对象的使用者。
public final class Functions {
    private final Map<String, Fun> functions = new LinkedHashMap<>();
    private final Set<String> pure = new HashSet<>();
    private final Map<Fun, Map<String, Integer>> labels = new HashMap<>();
    private final Map<Fun, Map<List<Integer>, Integer>> results = new HashMap<>();
    private int budget = 100000;

    public void prepare(IrModule m) {
        for (Fun f : m.funcs) functions.put(f.name, f);
        Inliner inliner = new Inliner();
        for (Fun f : m.funcs) inliner.run(f, functions);
        prune(m);
        localize(m);
        new GlobalScalars().run(m);
        for (Fun f : m.funcs) if (candidate(f)) pure.add(f.name);
        // 从候选集合中反复剔除调用非纯函数的成员，保留纯递归调用环。
        boolean changed;
        do {
            changed = pure.removeIf(name -> functions.get(name).code.stream()
                    .anyMatch(i -> i.op == CALL && !pure.contains(i.a.name)));
        } while (changed);
        for (Fun f : m.funcs) {
            if (pure.contains(f.name)) new Recursion(f).run();
        }
    }

    public Set<String> pureNames() {
        return Collections.unmodifiableSet(pure);
    }

    private static boolean candidate(Fun f) {
        if (f.type != ValueType.INT || f.name.equals("main")) return false;
        for (Obj obj : f.locals) if (obj.isArray()) return false;
        for (Ins i : f.code) {
            if (i.op == SYSTEM || i.op == INDEX || i.op == ADDRESS || i.op == ZERO
                    || i.op == LOAD && !scalar(i.a) || i.op == STORE && !scalar(i.c)) return false;
        }
        return true;
    }

    public void prune(IrModule m) {
        Set<String> reachable = new HashSet<>();
        Queue<String> queue = new ArrayDeque<>();
        queue.add("main");
        while (!queue.isEmpty()) {
            String name = queue.remove();
            if (!reachable.add(name)) continue;
            for (Ins i : functions.get(name).code) if (i.op == CALL) queue.add(i.a.name);
        }
        m.funcs.removeIf(f -> !reachable.contains(f.name));
    }

    private void localize(IrModule m) {
        Fun main = functions.get("main");
        Set<Obj> external = new HashSet<>();
        for (Fun f : m.funcs) {
            if (f == main) continue;
            for (Ins i : f.code) {
                if (i.a != null && i.a.obj != null) external.add(i.a.obj);
                if (i.c != null && i.c.obj != null) external.add(i.c.obj);
            }
        }
        Map<Obj, Arg> replacements = new HashMap<>();
        List<Ins> init = new ArrayList<>();
        for (Obj o : m.globals) {
            if (o.isArray() || external.contains(o) || o.symbol.isStatic()) continue;
            Obj local = new Obj(o.symbol, o.name, o.type, 1, false, List.of());
            main.locals.add(local);
            replacements.put(o, Arg.obj(local));
            int value = o.init.isEmpty() ? 0 : o.init.get(0);
            init.add(new Ins(STORE, Arg.imm(value, o.type), null, Arg.obj(local)));
        }
        m.globals.removeIf(replacements::containsKey);
        main.code.replaceAll(i -> {
            if (i.op == LOAD && replacements.containsKey(i.a.obj))
                return new Ins(LOAD, replacements.get(i.a.obj), null, i.c);
            if (i.op == STORE && replacements.containsKey(i.c.obj))
                return new Ins(STORE, i.a, null, replacements.get(i.c.obj));
            return i;
        });
        main.code.addAll(0, init);
    }

    // 所有调用点都传同一个常量，且函数内不改写这个形参时，可以直接替换读取。
    public boolean propagateArguments(IrModule m) {
        Map<Obj, Arg> constants = new HashMap<>();
        Set<Obj> varying = new HashSet<>();
        for (Fun f : m.funcs) {
            for (Ins i : f.code) {
                if (i.op == STORE && scalar(i.c)) varying.add(i.c.obj);
                if (i.op != CALL) continue;
                Fun callee = functions.get(i.a.name);
                for (int j = 0; j < i.args.size(); j++) {
                    Obj p = callee.params.get(j);
                    if (p.isArray()) continue;
                    Arg value = i.args.get(j);
                    if (!imm(value)) varying.add(p);
                    else {
                        Arg prev = constants.putIfAbsent(p, Arg.imm(value.value, p.type));
                        if (prev != null && prev.value != value.value) varying.add(p);
                    }
                }
            }
        }
        constants.keySet().removeAll(varying);
        if (constants.isEmpty()) return false;
        boolean changed = false;
        for (Fun f : m.funcs) {
            for (int k = 0; k < f.code.size(); k++) {
                Ins i = f.code.get(k);
                if (i.op != LOAD || !constants.containsKey(i.a.obj)) continue;
                f.code.set(k, new Ins(CAST, constants.get(i.a.obj), null, i.c));
                changed = true;
            }
        }
        return changed;
    }

    // 解释执行受指令预算和递归深度限制。失败时保留真实调用。
    public boolean foldCalls(IrModule m) {
        labels.clear();
        boolean changed = false;
        for (Fun f : m.funcs) {
            for (int k = 0; k < f.code.size() && budget > 0; k++) {
                Ins call = f.code.get(k);
                if (call.op != CALL || !pure.contains(call.a.name)
                        || !call.args.stream().allMatch(Flow::imm)) continue;
                List<Integer> args = new ArrayList<>();
                for (Arg a : call.args) args.add(a.value);
                Integer value = evaluate(functions.get(call.a.name), args, 0);
                if (value != null) {
                    f.code.set(k, new Ins(CAST, Arg.imm(value, call.c.type), null, call.c));
                    changed = true;
                }
            }
        }
        return changed;
    }

    private static Integer read(Arg a, Map<Integer, Integer> temps) {
        if (imm(a)) return a.value;
        return temps.get(a.temp);
    }

    private Integer evaluate(Fun f, List<Integer> args, int depth) {
        if (depth >= 64 || budget <= 0) return null;
        Map<List<Integer>, Integer> cache = results.computeIfAbsent(f, fun -> new HashMap<>());
        if (cache.containsKey(args)) return cache.get(args);
        Map<Obj, Integer> locals = new HashMap<>();
        Map<Integer, Integer> temps = new HashMap<>();
        for (int k = 0; k < args.size(); k++) {
            Obj p = f.params.get(k);
            locals.put(p, Arg.imm(args.get(k), p.type).value);
        }
        Map<String, Integer> jumps = labels.computeIfAbsent(f, fun -> {
            Map<String, Integer> result = new HashMap<>();
            for (int k = 0; k < fun.code.size(); k++) {
                Ins i = fun.code.get(k);
                if (i.op == LABEL) result.put(i.a.name, k);
            }
            return result;
        });
        for (int pc = 0; pc < f.code.size() && --budget >= 0; pc++) {
            Ins i = f.code.get(pc);
            Integer result;
            if (i.op == LABEL) continue;
            if (i.op == JUMP) {
                pc = jumps.get(i.a.name);
                continue;
            }
            if (i.op == LOAD) result = locals.get(i.a.obj);
            else if (i.op == CALL) {
                List<Integer> actual = new ArrayList<>();
                for (Arg a : i.args) {
                    Integer value = read(a, temps);
                    if (value == null) return null;
                    actual.add(value);
                }
                result = evaluate(functions.get(i.a.name), actual, depth + 1);
            } else {
                Integer x = read(i.a, temps);
                if (x == null) return null;
                if (i.op == RETURN) {
                    cache.put(args, x);
                    return x;
                }
                if (i.op == BRANCH) {
                    if (x != 0) pc = jumps.get(i.b.name);
                    continue;
                }
                if (i.op == STORE) {
                    locals.put(i.c.obj, Arg.imm(x, i.c.type).value);
                    continue;
                }
                Integer y = i.b == null ? Integer.valueOf(0) : read(i.b, temps);
                if (y == null) return null;
                result = ScalarPass.compute(i.op, x, y);
            }
            if (result == null) return null;
            temps.put(i.c.temp, Arg.imm(result, i.c.type).value);
        }
        return null;
    }
}
