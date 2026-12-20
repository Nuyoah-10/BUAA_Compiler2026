package optimizer.ir;

import frontend.semantic.ValueType;
import frontend.semantic.symbol.ObjectSymbol;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

final class Induction {
    private final Fun f;

    Induction(Fun f) {
        this.f = f;
    }

    private Arg number(int n) {
        return Arg.imm(n, ValueType.INT);
    }

    private Arg emit(List<Ins> out, Op op, Arg a, Arg b) {
        Arg c = Arg.temp(f.tempCount++, ValueType.INT);
        out.add(new Ins(op, a, b, c));
        return c;
    }

    private boolean from(Arg a, Ins i) {
        return temp(a) && definesTemp(i) && a.temp == i.c.temp;
    }

    Ins initial(int h) {
        Ins load = f.code.get(h + 1);
        if (load.op != LOAD || !scalar(load.a)) return null;
        for (int k = h - 1; k >= 0; k--) {
            Ins i = f.code.get(k);
            if (i.op == LABEL || i.op == BRANCH || i.op == JUMP || i.op == RETURN) break;
            if (i.op == STORE && i.c.obj == load.a.obj) return i;
        }
        return null;
    }

    // i = 0; while (i < n) { ...; i = i + 1; }，保留首次判断，n <= 0 时跳过。
    List<Ins> summarize(int h, int branch, int start, int back) {
        if (h == 0 || branch != h + 4 || back - start < 3) return null;
        List<Ins> code = f.code;
        Ins init = initial(h), left = code.get(h + 1), limit = code.get(h + 2);
        Ins cmp = code.get(h + 3);
        if (init == null || init.op != STORE || !scalar(init.c) || init.c.type != ValueType.INT
                || !imm(init.a) || init.a.value != 0 || left.op != LOAD || left.a.obj != init.c.obj
                || limit.op != LOAD || !scalar(limit.a) || limit.a.type != ValueType.INT
                || limit.a.obj == init.c.obj || cmp.op != LT || !from(cmp.a, left)
                || !from(cmp.b, limit) || !from(code.get(branch).a, cmp)) return null;
        Ins read = code.get(back - 3), add = code.get(back - 2), store = code.get(back - 1);
        if (read.op != LOAD || read.a.obj != init.c.obj || add.op != ADD || !from(add.a, read)
                || !imm(add.b) || add.b.value != 1 || store.op != STORE
                || store.c.obj != init.c.obj || !from(store.a, add)) return null;
        List<Ins> out = new ArrayList<>(code.subList(h + 1, start));
        Arg n = limit.c;
        List<Ins> body = code.subList(start, back - 3);
        if (!new LoopSum(f, out, init.c.obj, body).run(0, n, limit.a.obj)) return null;
        out.add(new Ins(STORE, n, null, init.c));
        return out;
    }

    // 已经通过入口判断，步长正好为 1 且界限不变，循环末尾只需判断是否相等。
    boolean reachesBound(int h, int branch, int start, int back) {
        if (back - start < 3 || branch < h + 3 || branch > h + 4) return false;
        List<Ins> code = f.code;
        Ins counter = code.get(h + 1), cmp = code.get(branch - 1);
        if (counter.op != LOAD || !scalar(counter.a) || counter.a.type != ValueType.INT
                || (cmp.op != LT && cmp.op != GT) || !from(cmp.a, counter)
                || !from(code.get(branch).a, cmp)) return false;
        Obj bound = null;
        if (branch == h + 4) {
            Ins load = code.get(h + 2);
            if (load.op != LOAD || !scalar(load.a) || !from(cmp.b, load)) return false;
            bound = load.a.obj;
        } else if (!imm(cmp.b)) return false;
        Ins read = code.get(back - 3), step = code.get(back - 2), store = code.get(back - 1);
        if (read.op != LOAD || read.a.obj != counter.a.obj
                || step.op != (cmp.op == LT ? ADD : SUB) || !from(step.a, read)
                || !imm(step.b) || step.b.value != 1 || store.op != STORE
                || store.c.obj != counter.a.obj || !from(store.a, step)) return false;
        for (Ins i : code.subList(start, back - 3)) {
            if (i.op == STORE && (i.c.obj == counter.a.obj || bound != null && i.c.obj == bound)) return false;
        }
        return true;
    }

    // 只处理步长固定、循环末尾更新一次的下标，首地址和偏移量必须不随迭代变化。
    void pointers(List<Ins> once, List<Ins> body, Set<Integer> variant) {
        int end = body.size();
        if (end < 4) return;
        Ins read = body.get(end - 3), add = body.get(end - 2), store = body.get(end - 1);
        if (read.op != LOAD || !scalar(read.a) || read.a.type != ValueType.INT
                || (add.op != ADD && add.op != SUB) || !from(add.a, read) || !imm(add.b)
                || store.op != STORE || !from(store.a, add) || store.c.obj != read.a.obj) return;
        int step = add.op == ADD ? add.b.value : -add.b.value;
        if (step != 1 && step != -1) return;
        Map<Integer, Ins> defs = new HashMap<>();
        for (int k = 0; k < end - 3; k++) {
            Ins i = body.get(k);
            if (i.op == STORE && i.c.obj == read.a.obj) return;
            if (definesTemp(i)) defs.put(i.c.temp, i);
        }
        LoopMemory fixed = new LoopMemory();
        fixed.collect(once);
        Map<List<?>, Arg> pointers = new HashMap<>();
        for (int k = 0; k < end - 3; k++) {
            Ins i = body.get(k);
            if (i.op != INDEX || i.c.type != ValueType.INT || variant.contains(i.a.temp)
                    || !temp(i.b) || !variant.contains(i.b.temp)) continue;
            // 沿唯一变化的操作数回溯，支持 a[i*n+j]、a[base+i+offset] 等地址。
            List<Ins> path = new ArrayList<>();
            Ins index = defs.get(i.b.temp);
            while (index != null && path.size() < 8 && index.c.type == ValueType.INT
                    && (index.op == ADD || index.op == SUB || index.op == MUL)) {
                boolean left = variant.contains(index.a.temp);
                if (left == variant.contains(index.b.temp)) break;
                path.add(index);
                index = defs.get(left ? index.a.temp : index.b.temp);
            }
            if (index == null || index.op != LOAD || index.a.obj != read.a.obj) continue;
            Collections.reverse(path);
            List<Object> key = new ArrayList<>();
            key.add(fixed.key(i.a));
            for (Ins op : path) {
                boolean left = variant.contains(op.a.temp);
                Arg rhs = left ? op.b : op.a;
                key.add(op.op);
                if (op.op == SUB) key.add(left);
                key.add(fixed.key(rhs));
            }
            if (pointers.containsKey(key)) {
                body.set(k, new Ins(LOAD, pointers.get(key), null, i.c));
                continue;
            }
            if (pointers.size() >= 4) continue;
            Arg first = emit(once, LOAD, read.a, null);
            Arg stride = number(4 * step);
            for (Ins op : path) {
                boolean left = variant.contains(op.a.temp);
                Arg rhs = left ? op.b : op.a;
                first = left ? emit(once, op.op, first, rhs) : emit(once, op.op, rhs, first);
                if (op.op == MUL) stride = emit(once, MUL, stride, rhs);
                if (op.op == SUB && !left) stride = emit(once, NEG, stride, null);
            }
            Arg address = emit(once, INDEX, i.a, first);
            String name = "_ptr" + address.temp;
            ObjectSymbol symbol = new ObjectSymbol(name, ValueType.INT, 0, false, false, false);
            Obj p = new Obj(symbol, name, ValueType.INT, 1, false, List.of());
            f.locals.add(p);
            pointers.put(key, Arg.obj(p));
            once.add(new Ins(STORE, address, null, Arg.obj(p)));
            body.set(k, new Ins(LOAD, Arg.obj(p), null, i.c));
            Arg next = emit(body, ADD, i.c, stride);
            body.add(new Ins(STORE, next, null, Arg.obj(p)));
        }
    }
}
