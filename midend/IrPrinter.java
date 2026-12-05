package midend;

//还没开始检查汇编时，就能观察 AST 是否已经被正确翻译

import midend.ir.IrModule;

public class IrPrinter {
    public String print(IrModule module) {
        StringBuilder text = new StringBuilder();
        //global 对象名 类型[元素数量] 初值列表
        //int a[3] = {1, 2, 3};
        //global _v0_a INT_ARRAY[3] [1, 2, 3]
        for (IrModule.Obj obj : module.globals) {
            text.append("global ")
                    .append(obj.name).append(" ")
                    .append(obj.type).append("[").append(obj.count).append("] ")
                    .append(obj.init).append("\n");
        }
        //string _str_0 hello\n
        for (IrModule.Str string : module.strings) {
            text.append("string ").append(string.name).append(" ")
                    .append(string.text.replace("\n", "\\n"))//把字符串内容中的真实换行，替换成可见的 \n
                    .append("\n");
        }
        //function _f_add INT
        for (IrModule.Fun fun : module.funcs) {
            text.append("\nfunction ").append(fun.name).append(" ")
                    .append(fun.type).append("\n");
            //  param _v0_a INT
            //  param _v1_b INT
            for (IrModule.Obj param : fun.params) {
                text.append("  param ").append(param.name).append(" ")
                        .append(param.type).append("\n");
            }
            //  local _v2_x INT[1]
            //  local _v3_nums INT_ARRAY[4]
            for (IrModule.Obj local : fun.locals) {
                text.append("  local ").append(local.name).append(" ")
                        .append(local.type).append("[").append(local.count).append("]\n");
            }
            for (IrModule.Ins ins : fun.code) {
                //  (ADD, %t0, 2, %t1)
                text.append("  (").append(ins.op).append(", ")
                        .append(show(ins.a)).append(", ").append(show(ins.b))
                        .append(", ").append(show(ins.c))
                        .append(ins.args.isEmpty() ? "" : ", " + ins.args)
                        .append(")\n");
            }
        }
        return text.toString();
    }

    //统一处理空操作数
    private String show(Object value) {
        return value == null ? "_" : value.toString();
    }
}
