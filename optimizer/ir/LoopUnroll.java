package optimizer.ir;

import frontend.semantic.ValueType;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// 入口已保证 n > 0。每组按原顺序执行四轮，最后单独处理剩下的 0 至 3 轮。
final class LoopUnroll {
    private final Fun f;
    private final List<Ins> out;

    LoopUnroll(Fun f, List<Ins> out) {
        this.f = f;
        this.out = out;
    }

    private Arg emit(Op op, Arg a, Arg b) {
        Arg c = Arg.temp(f.tempCount++, ValueType.INT);
        out.add(new Ins(op, a, b, c));
        return c;
    }

    private void branch(Op op, Arg a, Arg b, Arg target) {
        out.add(new Ins(BRANCH, emit(op, a, b), target, null));
    }

    boolean run(Arg counter, Arg limit, Arg label, List<Ins> body) {
        if (body.size() > 52 || f.code.size() > 3500 || imm(limit) && limit.value < 12) return false;
        int loads = 0, stores = 0, work = 0;
        for (Ins i : body) {
            if (i.op == SYSTEM || i.op == CALL || i.op == ZERO) return false;
            if (i.op == LOAD && temp(i.a)) loads++;
            if (i.op == STORE && temp(i.c)) stores++;
            if (i.op == MUL || i.op == DIV || i.op == MOD) work++;
        }
        if (loads + stores > 8 || work > 4) return false;
        if (!imm(limit) && (loads + stores == 0 || loads == 1 && stores == 1 && work == 0)) return false;

        Arg tail = Arg.label("_tail" + label.name);
        Arg done = Arg.label("_done" + label.name);
        Arg stop;
        if (imm(limit)) {
            stop = Arg.imm(limit.value / 4 * 4, ValueType.INT);
        } else {
            Arg four = Arg.imm(4, ValueType.INT);
            stop = emit(MUL, emit(DIV, limit, four), four);
            branch(EQ, stop, Arg.imm(0, ValueType.INT), tail);
        }
        out.add(new Ins(LABEL, label, null, null));
        for (int k = 0; k < 4; k++) out.addAll(Loops.cloneCode(f, body));
        Arg last = emit(LOAD, counter, null);
        branch(NE, last, stop, label);
        if (imm(limit) && limit.value == stop.value) return true;
        if (!imm(limit)) branch(EQ, last, limit, done);
        out.add(new Ins(LABEL, tail, null, null));
        out.addAll(body);
        branch(NE, emit(LOAD, counter, null), limit, tail);
        if (!imm(limit)) out.add(new Ins(LABEL, done, null, null));
        return true;
    }
}
