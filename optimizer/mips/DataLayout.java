package optimizer.mips;

import frontend.semantic.ValueType;
import midend.ir.IrModule;
import midend.ir.IrModule.Obj;
import midend.ir.IrModule.Str;

final class DataLayout {
    private DataLayout() {}

    static int width(ValueType type) {
        return type == ValueType.CHAR ? 1 : 4;
    }

    static void emit(IrModule module, StringBuilder out) {
        out.append(".data\n");
        for (Obj obj : module.globals) {
            out.append("  .align 2\n").append(obj.name).append(":\n");
            int size = width(obj.elementType());
            int n = Math.min(obj.init.size(), obj.count);
            while (n > 0 && obj.init.get(n - 1) == 0) n--;
            for (int i = 0; i < n; i++) {
                out.append(size == 1 ? "  .byte " : "  .word ").append(obj.init.get(i)).append('\n');
            }
            if (n < obj.count) out.append("  .space ").append((obj.count - n) * size).append('\n');
        }
        for (Str s : module.strings) {
            out.append(s.name).append(": .byte ");
            for (int i = 0; i < s.text.length(); i++) out.append((int) s.text.charAt(i)).append(", ");
            out.append("0\n");
        }
    }
}
