package optimizer.mips;

import frontend.semantic.ValueType;
import midend.ir.IrModule.*;
import static midend.ir.IrModule.Op.*;

// 仅缓存会重复递归的纯函数。下标相同不代表命中，还要逐个核对实参。
final class MemoTable {
    private final Arithmetic alu;
    private final Fun f;
    private final int offset;

    MemoTable(Arithmetic alu, Fun f, int offset) {
        this.alu = alu;
        this.f = f;
        this.offset = offset;
    }

    static boolean use(Fun f) {
        if (f.params.isEmpty() || f.params.size() > 2 || f.code.size() > 256) return false;
        for (Obj p : f.params) if (p.type != ValueType.INT) return false;
        int calls = 0;
        for (Ins i : f.code) {
            if (i.op == RETURN || i.op == JUMP) calls = 0;
            if (i.op == CALL && i.a.name.equals(f.name) && ++calls >= 2) return true;
        }
        return false;
    }

    void lookup() {
        String miss = "_miss" + f.name;
        if (f.params.size() == 2) {
            alu.emit("sll $t0, $a0, 5");
            alu.emit("addu $t0, $t0, $a0");
            alu.emit("xor $t0, $t0, $a1");
            alu.emit("andi $t0, $t0, 255");
        } else alu.emit("andi $t0, $a0, 255");
        alu.emit("sll $t0, $t0, 4");
        alu.emit("la $t1, _cache" + f.name);
        alu.emit("addu $t0, $t0, $t1");
        alu.emit("lw $t1, 12($t0)");
        alu.emit("beq $t1, $zero, " + miss);
        for (int k = 0; k < f.params.size(); k++) {
            alu.emit("lw $t1, " + 4 * k + "($t0)");
            alu.emit("bne $t1, $a" + k + ", " + miss);
        }
        alu.emit("lw $v0, 8($t0)");
        alu.emit("jr $ra");
        alu.label(miss);
    }

    void saveKeys() {
        alu.emit("sw $t0, " + offset + "($sp)");
        for (int k = 0; k < f.params.size(); k++) {
            alu.emit("sw $a" + k + ", " + (offset + 4 + 4 * k) + "($sp)");
        }
    }

    // 递归中子调用可能覆盖同一项，返回时重新写入这一层的实参和结果。
    void saveResult() {
        alu.emit("lw $t0, " + offset + "($sp)");
        for (int k = 0; k < f.params.size(); k++) {
            alu.emit("lw $t1, " + (offset + 4 + 4 * k) + "($sp)");
            alu.emit("sw $t1, " + 4 * k + "($t0)");
        }
        alu.emit("sw $v0, 8($t0)");
        alu.emit("li $t1, 1");
        alu.emit("sw $t1, 12($t0)");
    }
}
