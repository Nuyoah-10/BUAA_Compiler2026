package backend.mips;

// 计算具体偏移
// 目前把所有临时值都放栈上，性能一般
// 但递归和嵌套调用容易保证正确，后续寄存器分配可以从这里继续改进

import frontend.semantic.ValueType;
import midend.ir.IrModule;

import java.util.HashMap;
import java.util.Map;

public class StackFrame {
    //局部对象 → 偏移， x → 8
    private final Map<IrModule.Obj, Integer> objectOffsets = new HashMap<>();
    //时值编号 → 偏移，t0 → 20
    private final Map<Integer, Integer> tempOffsets = new HashMap<>();
    private final int frameSize;
    private final int raOffset;

    public StackFrame(IrModule.Fun fun) {
        // 每个参数槽统一4字节
        int offset = fun.maxArgs * 4;
        for (IrModule.Obj obj : fun.locals) {
            offset = align(offset, 4);
            objectOffsets.put(obj, offset);
            offset += obj.symbol.isParam() ? 4 : obj.count * width(obj.elementType());
        }
        //安排临时值
        offset = align(offset, 4);
        for (int i = 0; i < fun.tempCount; i++) {
            tempOffsets.put(i, offset);
            offset += 4;
        }
        raOffset = align(offset, 8);
        frameSize = align(raOffset + 4, 8);
    }

    public int objectOffset(IrModule.Obj obj) { //查询某局部对象的偏移
        Integer result = objectOffsets.get(obj);
        if (result == null) {
            throw new IllegalStateException("object is not local");
        }
        return result;
    }

    public int tempOffset(int id) { //查询某个临时值的偏移
        Integer result = tempOffsets.get(id);
        if (result == null) {
            throw new IllegalStateException("temporary is not allocated");
        }
        return result;
    }

    public int frameSize() { // 查询栈帧总大小
        return frameSize;
    }

    public int raOffset() { // 查询保存 $ra 的偏移
        return raOffset;
    }

    private int align(int value, int unit) {
        return (value + unit - 1) / unit * unit;
    }

    public static int width(ValueType type) {
        return type == ValueType.CHAR ? 1 : 4;
    }
}
