package midend;

//接口，待后续补充

import midend.ir.IrModule;

public class IrOptimizer {
    public void optimize(IrModule module) {
        for (IrModule.Fun function : module.funcs) {
            // 删除补零数量为零的操作
            function.code.removeIf(
                    ins -> ins.op == IrModule.Op.ZERO && ins.b.value == 0
            );
            // 从后往前删除，避免删除后跳过尚未检查的位置
            for (int i = function.code.size() - 2; i >= 0; i--) {
                IrModule.Ins ins = function.code.get(i);
                IrModule.Ins next = function.code.get(i + 1);

                if (ins.op == IrModule.Op.JUMP
                        && next.op == IrModule.Op.LABEL
                        && ins.a.name.equals(next.a.name)) {
                    function.code.remove(i);
                }
            }
        }
    }
}
