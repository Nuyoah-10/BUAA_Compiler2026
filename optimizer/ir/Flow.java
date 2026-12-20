package optimizer.ir;

import midend.ir.IrModule.*;
import java.util.*;
import java.util.function.UnaryOperator;

import static midend.ir.IrModule.Op.*;

// 函数内临时值和局部标量共用一套编号。数组形参只跟踪首地址。
public final class Flow {
    public static final class Block {
        public final int start;
        public int end;
        public final List<Block> next = new ArrayList<>(2);
        final List<Block> prev = new ArrayList<>(2);
        public final BitSet in = new BitSet(), out = new BitSet();
        private final BitSet use = new BitSet(), def = new BitSet();

        Block(int start) {
            this.start = start;
        }
    }

    public final List<Block> blocks = new ArrayList<>();
    private final Map<Obj, Integer> ids = new LinkedHashMap<>();
    public final int size;

    public static boolean temp(Arg a) {
        return a != null && a.kind == ArgKind.TEMP;
    }

    public static boolean imm(Arg a) {
        return a != null && a.kind == ArgKind.IMM;
    }

    public static boolean scalar(Arg a) {
        return a != null && a.kind == ArgKind.OBJ && !a.obj.global && !a.obj.isArray();
    }

    // STORE 的 c 可能是地址，不能把它当成新定义的临时值。
    public static boolean definesTemp(Ins i) {
        return i.op != STORE && temp(i.c);
    }

    public int id(Arg a) {
        if (temp(a)) return a.temp;
        return a == null || a.obj == null ? -1 : ids.getOrDefault(a.obj, -1);
    }

    public int def(Ins i) {
        return i.op == STORE && !scalar(i.c) ? -1 : id(i.c);
    }

    private void use(BitSet set, Arg a) {
        int n = id(a);
        if (n >= 0) set.set(n);
    }

    public void addUses(BitSet set, Ins i) {
        use(set, i.a);
        use(set, i.b);
        if (i.op == STORE && temp(i.c)) use(set, i.c);
        for (Arg a : i.args) use(set, a);
    }

    // 只替换输入位置的 TEMP，不改定义、标签或对象。
    public static Ins rewrite(Ins i, UnaryOperator<Arg> replace) {
        Arg a = temp(i.a) ? replace.apply(i.a) : i.a;
        Arg b = temp(i.b) ? replace.apply(i.b) : i.b;
        Arg c = i.op == STORE && temp(i.c) ? replace.apply(i.c) : i.c;
        List<Arg> args = i.args;
        for (int j = 0; j < i.args.size(); j++) {
            Arg old = i.args.get(j);
            if (!temp(old)) continue;
            Arg value = replace.apply(old);
            if (old != value) {
                if (args == i.args) args = new ArrayList<>(args);
                args.set(j, value);
            }
        }
        return a == i.a && b == i.b && c == i.c && args == i.args
                ? i : new Ins(i.op, a, b, c, args);
    }

    public Flow(Fun f) {
        for (Obj o : f.locals) {
            if (!o.isArray() || o.symbol.isParam()) ids.put(o, f.tempCount + ids.size());
        }
        size = f.tempCount + ids.size();
        Map<String, Block> labels = new HashMap<>();
        Block block = null;
        for (int k = 0; k < f.code.size(); k++) {
            Ins i = f.code.get(k);
            if (block == null || i.op == LABEL) {
                block = new Block(k);
                blocks.add(block);
            }
            if (i.op == LABEL) labels.put(i.a.name, block);
            block.end = k + 1;
            if (i.op == BRANCH || i.op == JUMP || i.op == RETURN) block = null;
        }
        for (int k = 0; k < blocks.size(); k++) {
            Block b = blocks.get(k);
            Ins last = f.code.get(b.end - 1);
            if (last.op == JUMP || last.op == BRANCH) {
                String target = last.op == JUMP ? last.a.name : last.b.name;
                b.next.add(Objects.requireNonNull(labels.get(target), target));
            }
            // BRANCH 为假时顺序执行。当前生成器通常在这里放一条 JUMP。
            if (last.op != JUMP && last.op != RETURN && k + 1 < blocks.size()) {
                b.next.add(blocks.get(k + 1));
            }
            for (Block next : b.next) next.prev.add(b);
            for (int j = b.end - 1; j >= b.start; j--) {
                Ins i = f.code.get(j);
                int d = def(i);
                if (d >= 0) {
                    b.def.set(d);
                    b.use.clear(d);
                }
                addUses(b.use, i);
            }
        }
        boolean changed;
        do {
            changed = false;
            for (int j = blocks.size() - 1; j >= 0; j--) {
                Block b = blocks.get(j);
                for (Block s : b.next) b.out.or(s.in);
                BitSet entry = (BitSet) b.out.clone();
                entry.andNot(b.def);
                entry.or(b.use);
                if (!entry.equals(b.in)) {
                    b.in.or(entry);
                    changed = true;
                }
            }
        } while (changed);
    }
}
