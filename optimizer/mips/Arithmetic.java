package optimizer.mips;

import midend.ir.IrModule.Op;
import java.util.Map;

// 本类只生成寄存器运算。输入不占用 t2、t8、t9，结果允许覆盖输入。
final class Arithmetic {
    private final StringBuilder out;
    Map<Integer, String> constants = Map.of();
    private int signOf = -1;

    void resetSign() {
        signOf = -1;
    }

    // t9 专用于被除数的符号位。同一基本块中连续求不同的商时可复用。
    private void sign(String x, int id) {
        if (id < 0 || signOf != id) emit("srl $t9, " + x + ", 31");
        signOf = id;
    }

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

    String constant(int n, String scratch) {
        if (n == 0) return "$zero";
        String r = constants.get(n);
        if (r != null) return r;
        emit("li " + scratch + ", " + n);
        return scratch;
    }

    void add(String d, String x, int n) {
        if (n == 0) move(d, x);
        else if (fits(n)) emit("addiu " + d + ", " + x + ", " + n);
        else {
            if (x.equals("$sp")) {
                emit("li $t8, " + n);
                emit("addu " + d + ", " + x + ", $t8");
            } else {
                String r = constant(n, "$t8");
                emit("addu " + d + ", " + x + ", " + r);
            }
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
        return immediate(op, d, x, n, -1);
    }

    boolean immediate(Op op, String d, String x, int n, int id) {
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
                divide(d, x, n, op == Op.MOD, id);
                return true;
            default: return false;
        }
    }

    static boolean shiftProduct(int n) {
        return n == 0 || Integer.bitCount(n) == 1 || Integer.bitCount(-n) == 1
                || n > 1 && (Integer.bitCount(n - 1) == 1 || Integer.bitCount(n + 1) == 1);
    }

    // 选择误差足够小的最短移位。舍入误差乘 |x| 后不能跨过下一个商。
    static int shift(long m) {
        for (int s = 0; s <= 30; s++) {
            long scale = 1L << (32 + s);
            if (factor(m, s) * m - scale <= (2L << s)) return s;
        }
        throw new IllegalArgumentException();
    }

    static long factor(long m, int shift) {
        return ((1L << (32 + shift)) + m - 1) / m;
    }

    private void divide(String d, String x, int n, boolean remainder, int id) {
        long m = Math.abs((long) n);
        if (m == 1) {
            move(d, remainder ? "$zero" : x);
            return;
        }
        int k = 63 - Long.numberOfLeadingZeros(m);
        if (remainder && m <= 65536 && (m & (m - 1)) == 0) {
            if (k == 1) sign(x, id);
            else {
                resetSign();
                emit("sra $t9, " + x + ", 31");
                emit("srl $t9, $t9, " + (32 - k));
            }
            emit("addu $t8, " + x + ", $t9");
            emit("andi $t8, $t8, " + (m - 1));
            emit("subu " + d + ", $t8, $t9");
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
            int shift = shift(m);
            int factor = (int) factor(m, shift);
            String r = constant(factor, "$t8");
            emit("mult " + x + ", " + r);
            emit("mfhi $t8");
            if (factor < 0) emit("addu $t8, $t8, " + x);
            if (shift > 0) emit("sra $t8, $t8, " + shift);
            sign(x, id);
            emit("addu " + q + ", $t8, $t9");
        }
        if (remainder) {
            // x % n 与 x % |n| 相同。
            if (power) emit("sll $t8, $t2, " + k);
            else if (!immediate(Op.MUL, "$t8", "$t2", (int) m)) {
                String r = constant((int) m, "$t8");
                emit("mul $t8, $t2, " + r);
            }
            emit("subu " + d + ", " + x + ", $t8");
        } else if (n < 0) emit("subu " + d + ", $zero, " + d);
    }
}
