package optimizer.mips;

import frontend.semantic.ValueType;
import midend.ir.IrModule;
import midend.ir.IrModule.*;
import optimizer.ir.BinaryRecurrence;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.*;

// 保留原始栈式后端作为关闭优化时的独立路径。此后端所有函数使用同一传参约定。
public final class OptimizedMipsGenerator {
    private final StringBuilder out = new StringBuilder();
    private final Arithmetic alu = new Arithmetic(out);
    private RegisterPlan plan;
    private Fun fun;
    private int zeroId;
    private Ins division;
    private int storeEnd, storeOffset;
    private String storeBase, storeReg;
    private final Map<String, Integer> chars = new HashMap<>();
    private final Set<Fun> cached = new HashSet<>();

    public String generate(IrModule module, Set<String> pure) {
        out.setLength(0);
        zeroId = 0;
        storeEnd = -1;
        chars.clear();
        for (Str s : module.strings) {
            if (s.text.length() == 1 && s.text.charAt(0) > 0 && s.text.charAt(0) < 128)
                chars.put(s.name, (int) s.text.charAt(0));
        }
        DataLayout.emit(module, out);
        cached.clear();
        for (Fun f : module.funcs) {
            if (pure.contains(f.name) && MemoTable.use(f)) {
                cached.add(f);
                out.append("  .align 2\n_cache").append(f.name).append(": .space 4096\n");
            }
        }
        out.append(".text\n.globl main\n");
        for (Fun f : module.funcs) if (f.name.equals("main")) function(f);
        for (Fun f : module.funcs) if (!f.name.equals("main")) function(f);
        return out.toString();
    }

    private void emit(String line) {
        alu.emit(line);
    }

    private void label(String name) {
        alu.label(name);
    }

    private void memory(String op, String r, int offset, String base) {
        if (!Arithmetic.fits(offset)) {
            alu.add("$t8", base, offset);
            offset = 0;
            base = "$t8";
        }
        // 紧邻同一地址的 sw 和 lw 之间没有改写寄存器，直接取刚写入的值。
        if (op.equals("lw") && out.length() == storeEnd && storeOffset == offset && base.equals(storeBase)) {
            alu.move(r, storeReg);
            return;
        }
        emit(op + " " + r + ", " + offset + "(" + base + ")");
        if (op.equals("sw")) {
            storeEnd = out.length();
            storeOffset = offset;
            storeBase = base;
            storeReg = r;
        }
    }

    private String read(Arg a, String scratch) {
        if (imm(a)) {
            return alu.constant(a.value, scratch);
        } else if (a.kind == ArgKind.LABEL) {
            emit("la " + scratch + ", " + a.name);
        } else {
            String r = plan.reg(a);
            if (r != null) return r;
            memory("lw", scratch, plan.slot(a), "$sp");
        }
        return scratch;
    }

    private String dest(Arg a) {
        String r = plan.reg(a);
        return r == null ? "$t2" : r;
    }

    // 只有标量值转 char 时才截断。INDEX 的类型描述元素，结果本身是32位地址。
    private void write(Arg a, String src, boolean truncate) {
        String r = plan.reg(a);
        if (truncate) {
            String d = dest(a);
            emit("andi " + d + ", " + src + ", 255");
            src = d;
        }
        if (r != null) alu.move(r, src);
        else memory("sw", src, plan.slot(a), "$sp");
    }

    private void restore() {
        for (Map.Entry<String, Integer> e : plan.saved.entrySet()) {
            memory("lw", e.getKey(), e.getValue(), "$sp");
        }
        if (plan.frameSize != 0) alu.add("$sp", "$sp", plan.frameSize);
    }

    private void function(Fun f) {
        fun = f;
        alu.constants = Map.of();
        alu.resetSign();
        division = null;
        plan = new RegisterPlan(f, cached.contains(f));
        MemoTable memo = cached.contains(f) ? new MemoTable(alu, f, plan.memoOffset) : null;
        label(f.name);
        int modulus = new BinaryRecurrence(f).modulus();
        if (modulus != 0) WideProduct.emit(alu, f.name, modulus);
        int guard = earlyReturn(f);
        int empty = guard < 0 ? emptyLoop(f) : -1;
        if (memo != null) memo.lookup();
        if (plan.frameSize != 0) alu.add("$sp", "$sp", -plan.frameSize);
        if (memo != null) memo.saveKeys();
        for (Map.Entry<String, Integer> e : plan.saved.entrySet()) {
            memory("sw", e.getKey(), e.getValue(), "$sp");
        }
        for (int k = 0; k < f.params.size(); k++) {
            Obj p = f.params.get(k);
            if (!plan.incoming(p)) continue;
            Arg a = Arg.obj(p);
            String src = "$a" + k;
            if (k >= 4) {
                src = dest(a);
                memory("lw", src, plan.frameSize + 4 * (k - 4), "$sp");
            }
            write(a, src, p.type == ValueType.CHAR);
        }
        alu.constants = plan.constants;
        plan.constants.forEach((n, r) -> emit("li " + r + ", " + n));
        MultiplyAdd chain = new MultiplyAdd(f, plan.uses);
        boolean needsExit = false;
        for (int k = 0; k < f.code.size(); k++) {
            if (k == empty) {
                k += 2;
                continue;
            }
            if (k == guard) {
                k += 4;
                continue;
            }
            Ins i = f.code.get(k);
            Ins next = at(k + 1);
            if (i.op == CALL || i.op == SYSTEM || i.op == LABEL || i.op == BRANCH || i.op == JUMP) {
                division = null;
                alu.resetSign();
            }
            if (i.op == MUL) division = null;
            if (chain.fused.contains(k)) {
                if (chain.first.containsKey(k)) emit("mtlo " + read(chain.first.get(k), "$t0"));
                String x = read(i.a, "$t0"), y = read(i.b, "$t1");
                emit("madd " + x + ", " + y);
                if (chain.last.containsKey(k)) {
                    Arg sum = chain.last.get(k);
                    emit("mflo " + dest(sum));
                    write(sum, dest(sum), false);
                }
                k++;
            } else if (i.op == CALL) {
                call(i, plan.tail[k]);
                if (plan.tail[k]) k++;
            } else if (i.op == RETURN) {
                if (i.a != null && !f.name.equals("main")) {
                    String r = read(i.a, "$v0");
                    if (f.type == ValueType.CHAR && i.a.type != ValueType.CHAR) {
                        emit("andi $v0, " + r + ", 255");
                    } else alu.move("$v0", r);
                }
                needsExit = true;
                if (next != null) emit("j _return_" + f.name);
            } else if (foldAddress(i, next)) {
                k++;
            } else if (zeroTest(i, next)) {
                int bits = Integer.numberOfTrailingZeros(i.b.value);
                String src = read(i.a, "$t0");
                String d = dest(i.c);
                if (bits <= 16) emit("andi " + d + ", " + src + ", " + ((1 << bits) - 1));
                else emit("sll " + d + ", " + src + ", " + (32 - bits));
                write(i.c, d, false);
            } else if (next != null && next.op == BRANCH && temp(next.a)
                    && (i.op == NOT || i.op == EQ || i.op == NE || i.op == LT || i.op == GT || i.op == LE || i.op == GE)
                    && i.c.temp == next.a.temp && plan.uses[i.c.temp] == 1) {
                k = branch(k + 1, i);
            } else if (i.op == BRANCH) {
                k = branch(k, null);
            } else {
                instruction(i);
            }
        }
        if (needsExit || f.name.equals("main")) {
            label("_return_" + f.name);
            if (f.name.equals("main")) {
                emit("li $v0, 10");
                emit("syscall");
            } else {
                if (memo != null) memo.saveResult();
                restore();
                emit("jr $ra");
            }
        }
    }

    // 形参 n <= 0 时若直接返回累加器的初值，就不必建立栈帧。
    private int emptyLoop(Fun f) {
        if (f.name.equals("main") || f.type != ValueType.INT || plan.saved.isEmpty()) return -1;
        Map<Integer, Integer> args = new HashMap<>();
        Map<Obj, Integer> init = new HashMap<>();
        int k = 0;
        while (k < f.code.size()) {
            Ins i = at(k);
            if (i.op == LOAD && scalar(i.a) && i.c.type == ValueType.INT) {
                int p = f.params.indexOf(i.a.obj);
                if (p < 0 || p >= 4) return -1;
                args.put(i.c.temp, p);
            } else if (i.op == STORE && scalar(i.c) && imm(i.a) && !i.c.obj.symbol.isParam()) {
                init.put(i.c.obj, Arg.imm(i.a.value, i.c.type).value);
            } else if (i.op != ADDRESS) break;
            k++;
        }
        if (k + 3 >= f.code.size()) return -1;
        Ins cmp = at(k), br = at(k + 1), jump = at(k + 2), body = at(k + 3);
        if (cmp.op != LT || !imm(cmp.a) || cmp.a.value != 0 || !temp(cmp.b) || !args.containsKey(cmp.b.temp)
                || plan.uses[cmp.c.temp] != 1 || br.op != BRANCH || !same(br.a, cmp.c)
                || jump.op != JUMP || body.op != LABEL || !body.a.name.equals(br.b.name)) return -1;
        for (int j = k + 4; j + 2 < f.code.size(); j++) {
            if (at(j).op != LABEL || !at(j).a.name.equals(jump.a.name)) continue;
            Ins load = at(j + 1), ret = at(j + 2);
            if (load.op != LOAD || !init.containsKey(load.a.obj) || ret.op != RETURN
                    || !same(ret.a, load.c)) return -1;
            String start = "_work" + f.name;
            emit("bgtz $a" + args.get(cmp.b.temp) + ", " + start);
            emit("li $v0, " + init.get(load.a.obj));
            emit("jr $ra");
            label(start);
            return k;
        }
        return -1;
    }

    // 递归出口若只比较形参并返回常量，就在建立栈帧之前处理。
    private int earlyReturn(Fun f) {
        if (f.type == ValueType.CHAR || f.name.equals("main")) return -1;
        int k = 0;
        Map<Integer, Integer> params = new HashMap<>();
        while (k < f.code.size()) {
            Ins i = at(k);
            if (i.op != LOAD && i.op != ADDRESS) break;
            int index = f.params.indexOf(i.a.obj);
            if (index < 0) return -1;
            if (index < 4 && i.c.type == ValueType.INT) params.put(i.c.temp, index);
            k++;
        }
        if (k + 5 >= f.code.size()) return -1;
        Ins cmp = at(k), br = at(k + 1), jump = at(k + 2);
        Ins hit = at(k + 3), ret = at(k + 4), miss = at(k + 5);
        if (!EnumSet.of(EQ, NE, LT, LE, GT, GE).contains(cmp.op)
                || !temp(cmp.a) || !params.containsKey(cmp.a.temp)
                || !imm(cmp.b) && !(temp(cmp.b) && params.containsKey(cmp.b.temp))
                || plan.uses[cmp.c.temp] != 1 || br.op != BRANCH || !same(br.a, cmp.c)
                || jump.op != JUMP || hit.op != LABEL || !br.b.name.equals(hit.a.name)
                || ret.op != RETURN || !(imm(ret.a) || f.type == ValueType.VOID && ret.a == null)
                || miss.op != LABEL
                || !jump.a.name.equals(miss.a.name)) return -1;
        for (Ins i : f.code) {
            if (i == br) continue;
            if (i.op == JUMP && i.a.name.equals(hit.a.name)
                    || i.op == BRANCH && i.b.name.equals(hit.a.name)) return -1;
        }
        String next = "_start" + f.name;
        String x = "$a" + params.get(cmp.a.temp);
        String y = temp(cmp.b) ? "$a" + params.get(cmp.b.temp) : read(cmp.b, "$t0");
        if (cmp.op == EQ || cmp.op == NE) {
            emit((cmp.op == EQ ? "bne " : "beq ") + x + ", " + y + ", " + next);
        } else {
            boolean swap = cmp.op == GT || cmp.op == LE;
            alu.binary(LT, "$t1", swap ? y : x, swap ? x : y);
            emit((cmp.op == LT || cmp.op == GT ? "beq " : "bne ") + "$t1, $zero, " + next);
        }
        if (ret.a != null) emit("li $v0, " + ret.a.value);
        emit("jr $ra");
        label(next);
        return k;
    }

    // 常量下标直接并入访存偏移，避免先生成一个只使用一次的地址。
    private boolean foldAddress(Ins i, Ins next) {
        if (i.op != INDEX || !imm(i.b) || next == null || plan.uses[i.c.temp] != 1) return false;
        int offset = i.b.value * DataLayout.width(i.c.type);
        if (next.op == LOAD && same(i.c, next.a)) {
            String d = dest(next.c);
            memory(i.c.type == ValueType.CHAR ? "lbu" : "lw", d, offset, read(i.a, "$t0"));
            write(next.c, d, false);
        } else if (next.op == STORE && same(i.c, next.c)) {
            memory(i.c.type == ValueType.CHAR ? "sb" : "sw", read(next.a, "$t0"), offset, read(i.a, "$t1"));
        } else return false;
        return true;
    }

    private boolean same(Arg a, Arg b) {
        return temp(a) && temp(b) && a.temp == b.temp || imm(a) && imm(b) && a.value == b.value;
    }

    private boolean zeroTest(Ins i, Ins next) {
        if (i.op != MOD || !imm(i.b) || Integer.bitCount(i.b.value) != 1 || i.b.value <= 1
                || next == null || plan.uses[i.c.temp] != 1 || i.c.type != ValueType.INT) return false;
        if (next.op == BRANCH || next.op == NOT) return same(next.a, i.c);
        return (next.op == EQ || next.op == NE) && same(next.a, i.c) && imm(next.b) && next.b.value == 0;
    }

    private Ins at(int k) {
        return k < fun.code.size() ? fun.code.get(k) : null;
    }

    // 真分支紧跟假跳转时反转条件，同时省掉跳转和布尔值的物化。
    private int branch(int k, Ins cmp) {
        Ins br = at(k), jump = at(k + 1), target = at(k + 2);
        boolean invert = jump != null && jump.op == JUMP && target != null
                && target.op == LABEL && br.b.name.equals(target.a.name);
        String label = invert ? jump.a.name : br.b.name;
        if (cmp != null && imm(cmp.a) && cmp.a.value == 0 && temp(cmp.b)) {
            Op reverse = switch (cmp.op) {
                case LT -> GT;
                case LE -> GE;
                case GT -> LT;
                case GE -> LE;
                default -> cmp.op;
            };
            cmp = new Ins(reverse, cmp.b, cmp.a, cmp.c);
        }
        String x = read(cmp == null ? br.a : cmp.a, "$t0");
        String y = "$zero";
        boolean nonzero = true;
        if (cmp != null) {
            String sign = signBranch(cmp, invert);
            if (sign != null) {
                emit(sign + " " + x + ", " + label);
                return invert ? k + 1 : k;
            }
            if (cmp.op == NOT) nonzero = false;
            else if (cmp.op == EQ || cmp.op == NE) {
                y = read(cmp.b, "$t1");
                nonzero = cmp.op == NE;
            } else {
                boolean swap = cmp.op == GT || cmp.op == LE;
                if (swap && imm(cmp.b) && Arithmetic.fits(1L + cmp.b.value)) {
                    alu.immediate(LT, "$t2", x, cmp.b.value + 1);
                    nonzero = cmp.op == LE;
                } else {
                    nonzero = cmp.op == LT || cmp.op == GT;
                    if (swap || !imm(cmp.b) || !alu.immediate(LT, "$t2", x, cmp.b.value)) {
                        String r = read(cmp.b, "$t1");
                        alu.binary(LT, "$t2", swap ? r : x, swap ? x : r);
                    }
                }
                x = "$t2";
            }
        }
        emit((nonzero != invert ? "bne " : "beq ") + x + ", " + y + ", " + label);
        return invert ? k + 1 : k;
    }

    private String signBranch(Ins cmp, boolean invert) {
        if (!imm(cmp.b) || cmp.b.value != 0) return null;
        switch (cmp.op) {
            case LT: return invert ? "bgez" : "bltz";
            case LE: return invert ? "bgtz" : "blez";
            case GT: return invert ? "blez" : "bgtz";
            case GE: return invert ? "bltz" : "bgez";
            default: return null;
        }
    }

    private void call(Ins i, boolean tail) {
        for (int k = 0; k < i.args.size(); k++) {
            Arg a = i.args.get(k);
            if (k < 4) {
                String dest = "$a" + k;
                alu.move(dest, read(a, dest));
            } else memory("sw", read(a, "$t0"), (k - 4) * 4, "$sp");
        }
        if (tail) {
            restore();
            emit("j " + i.a.name);
        } else {
            emit("jal " + i.a.name);
            if (i.c != null && plan.uses[i.c.temp] > 0) write(i.c, "$v0", false);
        }
    }

    private void system(Ins i) {
        if (i.a.value == 4 && i.args.get(0).kind == ArgKind.LABEL) {
            Integer ch = chars.get(i.args.get(0).name);
            if (ch != null) {
                emit("li $a0, " + ch);
                emit("li $v0, 11");
                emit("syscall");
                return;
            }
        }
        for (int k = 0; k < i.args.size(); k++) {
            String dest = "$a" + k;
            alu.move(dest, read(i.args.get(k), dest));
        }
        emit("li $v0, " + i.a.value);
        emit("syscall");
        if (i.c != null && plan.uses[i.c.temp] > 0) write(i.c, "$v0", i.c.type == ValueType.CHAR);
    }

    private String address(Arg a, String scratch) {
        if (temp(a)) return read(a, scratch);
        if (a.obj.global) emit("la " + scratch + ", " + a.obj.name);
        else if (a.obj.symbol.isParam()) return read(a, scratch);
        else alu.add(scratch, "$sp", plan.array(a.obj));
        return scratch;
    }

    private void zero(Ins i) {
        int count = i.b.value;
        if (count == 0) return;
        int width = DataLayout.width(i.a.type);
        String op = width == 1 ? "sb" : "sw";
        String address = read(i.a, "$t0");
        if (count <= 12) {
            for (int k = 0; k < count; k++) memory(op, "$zero", k * width, address);
            return;
        }
        alu.move("$t0", address);
        int rest = count % 8;
        alu.add("$t1", "$t0", (count - rest) * width);
        String loop = "_clear_" + zeroId++;
        label(loop);
        for (int k = 0; k < 8; k++) memory(op, "$zero", k * width, "$t0");
        alu.add("$t0", "$t0", 8 * width);
        emit("bne $t0, $t1, " + loop);
        for (int k = 0; k < rest; k++) memory(op, "$zero", k * width, "$t0");
    }

    private void instruction(Ins i) {
        switch (i.op) {
            case LABEL: label(i.a.name); return;
            case JUMP: emit("j " + i.a.name); return;
            case SYSTEM: system(i); return;
            case ZERO: zero(i); return;
            case STORE: {
                if (scalar(i.c) && imm(i.a) && plan.reg(i.c) != null) {
                    emit("li " + dest(i.c) + ", " + Arg.imm(i.a.value, i.c.type).value);
                    return;
                }
                String src = read(i.a, "$t0");
                boolean ch = i.c.type == ValueType.CHAR;
                if (scalar(i.c)) write(i.c, src, ch && i.a.type != ValueType.CHAR);
                else memory(ch ? "sb" : "sw", src, 0, address(i.c, "$t1"));
                return;
            }
            default: break;
        }
        String d = dest(i.c);
        boolean truncate = i.c.type == ValueType.CHAR;
        switch (i.op) {
            case ADDRESS:
                write(i.c, address(i.a, d), false);
                return;
            case INDEX: {
                String base = read(i.a, "$t0");
                int width = DataLayout.width(i.c.type);
                if (imm(i.b)) alu.add(d, base, i.b.value * width);
                else {
                    String index = read(i.b, "$t1");
                    if (width == 4) {
                        emit("sll $t1, " + index + ", 2");
                        index = "$t1";
                    }
                    alu.binary(ADD, d, base, index);
                }
                truncate = false;
                break;
            }
            case LOAD:
                if (scalar(i.a)) {
                    write(i.c, read(i.a, d), false);
                    return;
                }
                memory(truncate ? "lbu" : "lw", d, 0, address(i.a, "$t0"));
                truncate = false;
                break;
            case CAST:
                write(i.c, read(i.a, "$t0"), truncate && i.a.type != ValueType.CHAR);
                return;
            case NEG: alu.binary(SUB, d, "$zero", read(i.a, "$t0")); break;
            case NOT:
                emit("sltiu " + d + ", " + read(i.a, "$t0") + ", 1");
                break;
            default:
                Arg a = i.a, b = i.b;
                if (imm(a) && (i.op == ADD || i.op == MUL)) {
                    a = i.b;
                    b = i.a;
                }
                if (i.op == DIV || i.op == MOD) {
                    // 同一基本块内乘除寄存器未被覆盖时，商和余数只需一次 div。
                    if (division != null && same(a, division.a) && same(b, division.b)) {
                        emit((i.op == DIV ? "mflo " : "mfhi ") + d);
                        break;
                    }
                    division = imm(b) ? null : i;
                }
                String x = read(a, "$t0");
                if (!imm(b) || !alu.immediate(i.op, d, x, b.value, a.temp)) {
                    alu.binary(i.op, d, x, read(b, "$t1"));
                }
        }
        write(i.c, d, truncate);
    }
}
