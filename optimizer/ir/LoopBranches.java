package optimizer.ir;

import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// 处理含分支的循环。要求头部只有一条条件跳转，保留所有原有出口。
final class LoopBranches {
    private final Fun f;
    private final List<Ins> code;

    LoopBranches(Fun f) {
        this.f = f;
        code = f.code;
    }

    private int end(int start) {
        int i = start;
        while (i < code.size()) {
            Op op = code.get(i).op;
            if (op == LABEL || op == BRANCH || op == JUMP || op == RETURN) break;
            i++;
        }
        return i;
    }

    private boolean label(int i, Arg a) {
        return i < code.size() && code.get(i).op == LABEL && code.get(i).a.name.equals(a.name);
    }

    private boolean branch(int i) {
        return i + 2 < code.size() && code.get(i).op == BRANCH && code.get(i + 1).op == JUMP
                && label(i + 2, code.get(i).b);
    }

    private int backEdge(int h, int b) {
        if (!branch(b)) return -1;
        for (int k = b + 3; k + 1 < code.size(); k++) {
            Ins i = code.get(k);
            if (i.op == JUMP && i.a.name.equals(code.get(h).a.name)
                    && label(k + 1, code.get(b + 1).a)) return k;
        }
        return -1;
    }

    // 含分支的循环先尝试求值。循环内的标签只允许从循环内部到达。
    void evaluate(LoopEvaluator evaluator) {
        Map<String, Integer> incoming = new HashMap<>();
        for (Ins i : code) {
            if (i.op == BRANCH || i.op == JUMP)
                incoming.merge(i.op == BRANCH ? i.b.name : i.a.name, 1, Integer::sum);
        }
        for (int h = code.size() - 1; h >= 0; h--) {
            if (code.get(h).op != LABEL) continue;
            int b = end(h + 1), back = backEdge(h, b);
            if (back < 0 || back - h >= 144 || end(b + 3) == back) continue;
            List<Ins> loop = code.subList(h, back + 1);
            Map<String, Integer> jumps = new HashMap<>();
            for (Ins i : loop) {
                if (i.op == BRANCH || i.op == JUMP)
                    jumps.merge(i.op == BRANCH ? i.b.name : i.a.name, 1, Integer::sum);
            }
            boolean single = true;
            for (Ins i : loop) {
                if (i.op == LABEL && !Objects.equals(jumps.get(i.a.name), incoming.get(i.a.name))) single = false;
            }
            if (!single) continue;
            List<Ins> result = evaluator.evaluate(h, loop, code.get(back + 1).a);
            if (result == null) continue;
            loop.clear();
            code.addAll(h, result);
        }
    }

    // 若每轮走同一个分支，把选择提前到循环外，让两边分别参加循环化简。
    void split() {
        int budget = 512;
        for (int h = code.size() - 1; h >= 0 && budget > 0; h--) {
            if (code.get(h).op != LABEL) continue;
            int b = end(h + 1), back = backEdge(h, b);
            if (back < 0 || back - h > 96) continue;
            int cond = end(b + 3);
            if (!branch(cond) || cond >= back) continue;
            int yesEnd = end(cond + 3);
            if (yesEnd >= back) continue;
            int no = yesEnd, join = yesEnd;
            if (code.get(yesEnd).op == JUMP) {
                no = yesEnd + 1;
                join = end(no + 1);
                if (!label(join, code.get(yesEnd).a)) continue;
            }
            if (!label(no, code.get(cond + 1).a) || join >= back || end(join + 1) != back) continue;
            Set<Obj> writes = new HashSet<>();
            for (Ins i : code.subList(h + 1, back)) if (i.op == STORE) writes.add(i.c.obj);
            boolean fixed = true;
            for (Ins i : code.subList(b + 3, cond)) {
                if (i.op == LOAD) {
                    if (!scalar(i.a) || writes.contains(i.a.obj)) fixed = false;
                } else if (!ScalarPass.COMPUTE.contains(i.op) || i.op == DIV || i.op == MOD) fixed = false;
            }
            if (!fixed) continue;

            Arg head = code.get(h).a, exit = code.get(b + 1).a;
            Arg other = Arg.label("_else" + head.name);
            Arg done = Arg.label("_thenEnd" + head.name);
            Arg next = Arg.label("_test" + head.name);
            Arg body = Arg.label("_body" + head.name);
            List<Ins> out = new ArrayList<>(code.subList(b + 3, cond));
            Arg enter = Arg.label("_then" + head.name);
            out.add(new Ins(BRANCH, code.get(cond).a, enter, null));
            out.add(new Ins(JUMP, other, null, null));
            out.add(new Ins(LABEL, enter, null, null));
            out.addAll(code.subList(h, b + 1));
            out.add(new Ins(JUMP, done, null, null));
            out.add(code.get(b + 2));
            out.addAll(code.subList(cond + 3, yesEnd));
            out.addAll(code.subList(join + 1, back + 1));
            out.add(new Ins(LABEL, done, null, null));
            out.add(new Ins(JUMP, exit, null, null));
            out.add(new Ins(LABEL, other, null, null));
            out.add(new Ins(LABEL, next, null, null));
            List<Ins> copy = new ArrayList<>(code.subList(h + 1, b));
            copy.add(new Ins(BRANCH, code.get(b).a, body, null));
            copy.add(code.get(b + 1));
            copy.add(new Ins(LABEL, body, null, null));
            if (no < join) copy.addAll(code.subList(no + 1, join));
            copy.addAll(code.subList(join + 1, back));
            out.addAll(Loops.cloneCode(f, copy));
            out.add(new Ins(JUMP, next, null, null));
            budget -= out.size() - (back + 1 - h);
            code.subList(h, back + 1).clear();
            code.addAll(h, out);
        }
    }

    // 入口先跳到条件，末尾直接回到循环体。continue 仍然跳到原测试标签。
    void rotate() {
        for (int h = code.size() - 1; h >= 0; h--) {
            if (code.get(h).op != LABEL) continue;
            int b = end(h + 1), back = backEdge(h, b);
            if (back < 0) continue;
            List<Ins> out = new ArrayList<>();
            out.add(code.get(back));
            out.addAll(code.subList(b + 2, back));
            out.addAll(code.subList(h, b + 1));
            code.subList(h, back + 1).clear();
            code.addAll(h, out);
        }
    }
}
