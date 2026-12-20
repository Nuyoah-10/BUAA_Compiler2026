package optimizer.mips;

import midend.ir.IrModule.Op;

// 本类只生成寄存器运算。输入不占用 t2、t8、t9，结果允许覆盖输入。
final class Arithmetic {
    private final StringBuilder out;

    Arithmetic(StringBuilder out) {
        this.out = out;
    }

    void emit(String text) {
        out.append("  ").append(text).append('\n');
    }

    void label(String name) {
        out.append(name).append(":\n");
    }

    void move(String d, String x) {
        if (!d.equals(x)) emit("move " + d + ", " + x);
    }

    static boolean fits(long n) {
        return n >= Short.MIN_VALUE && n <= Short.MAX_VALUE;
    }

    void add(String d, String x, int n) {
        if (n == 0) move(d, x);
        else if (fits(n)) emit("addiu " + d + ", " + x + ", " + n);
        else {
            emit("li $t8, " + n);
            emit("addu " + d + ", " + x + ", $t8");
        }
    }

    void binary(Op op, String d, String x, String y) {
        String xy = d + ", " + x + ", " + y;
        String yx = d + ", " + y + ", " + x;
        switch (op) {
            case ADD: emit("addu " + xy); break;
            case SUB: emit("subu " + xy); break;
            case MUL:
                emit("mul " + xy);
                break;
            case DIV:
            case MOD:
                emit("div " + x + ", " + y);
                emit((op == Op.DIV ? "mflo " : "mfhi ") + d);
                break;
            case LT: emit("slt " + xy); break;
            case GT: emit("slt " + yx); break;
            case LE:
            case GE:
                emit("slt " + (op == Op.LE ? yx : xy));
                emit("xori " + d + ", " + d + ", 1");
                break;
            case EQ:
            case NE:
                emit("xor " + xy);
                emit(op == Op.EQ ? "sltiu " + d + ", " + d + ", 1"
                        : "sltu " + d + ", $zero, " + d);
                break;
            default: throw new IllegalArgumentException(op.name());
        }
    }

    boolean immediate(Op op, String d, String x, int n) {
        switch (op) {
            case ADD: add(d, x, n); return true;
            case SUB: add(d, x, -n); return true;
            case LE:
                if (!fits((long) n + 1)) return false;
                n++;
                emit("slti " + d + ", " + x + ", " + n);
                return true;
            case EQ:
            case NE:
                if (n != 0) return false;
                emit(op == Op.EQ ? "sltiu " + d + ", " + x + ", 1"
                        : "sltu " + d + ", $zero, " + x);
                return true;
            case LT:
                if (!fits(n)) return false;
                emit("slti " + d + ", " + x + ", " + n);
                return true;
            case MUL:
                if (n == 0) move(d, "$zero");
                else if (n == -1) emit("subu " + d + ", $zero, " + x);
                else if (n < 0 && Integer.bitCount(-n) == 1) {
                    emit("sll $t8, " + x + ", " + Integer.numberOfTrailingZeros(-n));
                    emit("subu " + d + ", $zero, $t8");
                } else if (Integer.bitCount(n) == 1) {
                    emit("sll " + d + ", " + x + ", " + Integer.numberOfTrailingZeros(n));
                } else if (n > 1 && Integer.bitCount(n - 1) == 1) {
                    emit("sll $t8, " + x + ", " + Integer.numberOfTrailingZeros(n - 1));
                    emit("addu " + d + ", $t8, " + x);
                } else if (n > 1 && Integer.bitCount(n + 1) == 1) {
                    emit("sll $t8, " + x + ", " + Integer.numberOfTrailingZeros(n + 1));
                    emit("subu " + d + ", $t8, " + x);
                } else return false;
                return true;
            case DIV:
            case MOD:
                if (n == 0 || n == -1) return false;
                divide(d, x, n, op == Op.MOD);
                return true;
            default: return false;
        }
    }

    private void divide(String d, String x, int n, boolean remainder) {
        long m = Math.abs((long) n);
        if (m == 1) {
            move(d, remainder ? "$zero" : x);
            return;
        }
        int k = 63 - Long.numberOfLeadingZeros(m);
        if (remainder && m == 2) {
            emit("srl $t8, " + x + ", 31");
            emit("addu $t9, " + x + ", $t8");
            emit("andi $t9, $t9, 1");
            emit("subu " + d + ", $t9, $t8");
            return;
        }
        boolean power = (m & (m - 1)) == 0;
        String q = remainder ? "$t2" : d;
        if (power) {
            // 负数先加 2^k-1 再右移，保证向零截断。
            if (k == 1) emit("srl $t8, " + x + ", 31");
            else {
                emit("sra $t8, " + x + ", 31");
                emit("srl $t8, $t8, " + (32 - k));
            }
            emit("addu $t8, " + x + ", $t8");
            emit("sra " + q + ", $t8, " + k);
        } else {
            // 选择误差足够小的最短移位。舍入误差乘 |x| 后不能跨过下一个商。
            int shift = 0;
            long scale, factor;
            do {
                scale = 1L << (32 + shift);
                factor = (scale + m - 1) / m;
                if (factor * m - scale <= (2L << shift)) break;
                shift++;
            } while (true);
            emit("li $t8, " + (int) factor);
            emit("mult " + x + ", $t8");
            emit("mfhi $t8");
            if ((int) factor < 0) emit("addu $t8, $t8, " + x);
            if (shift > 0) emit("sra $t8, $t8, " + shift);
            emit("srl $t9, " + x + ", 31");
            emit("addu " + q + ", $t8, $t9");
        }
        if (remainder) {
            // x % n 与 x % |n| 相同。
            if (power) emit("sll $t8, $t2, " + k);
            else if (!immediate(Op.MUL, "$t8", "$t2", (int) m)) {
                emit("li $t8, " + m);
                emit("mul $t8, $t2, $t8");
            }
            emit("subu " + d + ", " + x + ", $t8");
        } else if (n < 0) emit("subu " + d + ", $zero, " + d);
    }
}
