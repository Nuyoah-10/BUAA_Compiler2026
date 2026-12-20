package optimizer.mips;

// 仅用于已证明等价的递推。先检查实参范围，范围外继续执行原函数体。
final class WideProduct {
    private WideProduct() {}

    static void emit(Arithmetic alu, String name, int m) {
        String normal = "_normal" + name, negative = "_negative" + name, done = "_done" + name;
        int k = 32 - Integer.numberOfLeadingZeros(m - 1);
        alu.emit("li $t2, " + m);
        alu.emit("sltu $t0, $a0, $t2");
        alu.emit("beq $t0, $zero, " + normal);
        alu.emit("srl $t0, $a1, " + k);
        alu.emit("bne $t0, $zero, " + normal);
        alu.emit("multu $a0, $a1");
        alu.emit("mflo $v0");
        if (Integer.bitCount(m) == 1) {
            alu.emit("addiu $t2, $t2, -1");
            alu.emit("and $v0, $v0, $t2");
        } else {
            // p < 2^(2k)，取 p >> (k-1) 再乘向上取整的倒数。
            // 截低位和倒数取整各引入小于 1 的反向误差，商至多相差 1。
            int factor = (int) (((1L << (31 + k)) + m - 1) / m);
            alu.emit("mfhi $t0");
            alu.emit("sll $t0, $t0, " + (33 - k));
            alu.emit("srl $t1, $v0, " + (k - 1));
            alu.emit("or $t0, $t0, $t1");
            alu.emit("li $t1, " + factor);
            alu.emit("multu $t0, $t1");
            alu.emit("mfhi $t0");
            alu.emit("multu $t0, $t2");
            alu.emit("mflo $t0");
            alu.emit("subu $v0, $v0, $t0");
            // -m <= r < 2m，m <= 2^30，所以可直接按有符号数修正。
            alu.emit("bltz $v0, " + negative);
            alu.emit("sltu $t0, $v0, $t2");
            alu.emit("bne $t0, $zero, " + done);
            alu.emit("subu $v0, $v0, $t2");
            alu.label(done);
            alu.emit("jr $ra");
            alu.label(negative);
            alu.emit("addu $v0, $v0, $t2");
        }
        alu.emit("jr $ra");
        alu.label(normal);
    }
}
