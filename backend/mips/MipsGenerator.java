package backend.mips;

//读取IrModule,生成MIPS文本
//之后由IOHandler写进mips.txt

import frontend.semantic.ValueType;
import midend.ir.IrModule;


public class MipsGenerator {
    private final StringBuilder text = new StringBuilder();
    private IrModule module;//整个IR程序
    private IrModule.Fun function;
    private StackFrame frame;//当前函数栈帧布局
    private int zeroId;//数组补零循环编号

    //li $t0, 3
    private void li(String reg, int value) {
        text.append("  li ").append(reg).append(", ").append(value).append("\n");
    }

    private void addiu(String dst, String src, int value) {
        if (value < Short.MIN_VALUE || value > Short.MAX_VALUE) {
            // addiu 不能直接编码超出有符号 16 位范围的立即数
            li("$t8", value);
            text.append("  addu ").append(dst).append(", ").append(src).append(", $t8\n");
            return;
        }
        text.append("  addiu ").append(dst).append(", ").append(src).append(", ")
                .append(value).append("\n");
    }

    private void lw(String reg, int offset, String base) {
        memory("lw", reg, offset, base);
    }

    private void sw(String reg, int offset, String base) {
        memory("sw", reg, offset, base);
    }

    //op reg, offset(base)
    //如果偏移超出有符号 16 位范围，就先算出完整地址
    //lw("$t0", 40000, "$sp");

    //li $t8, 40000
    //addu $t8, $sp, $t8
    //lw $t0, 0($t8)
    private void memory(String op, String reg, int offset, String base) {
        if (offset < Short.MIN_VALUE || offset > Short.MAX_VALUE) {
            li("$t8", offset);
            text.append("  addu $t8, ").append(base).append(", $t8\n");
            base = "$t8";
            offset = 0;
        }
        text.append("  ").append(op).append(" ").append(reg).append(", ").append(offset)
                .append("(").append(base).append(")\n");
    }

    //andi $t0, $t0, 255 把char结果限制在8位
    private void normalize(String reg, ValueType type) {
        if (type == ValueType.CHAR) {
            text.append("  andi ").append(reg).append(", ").append(reg).append(", 255\n");
        }
    }

    //寄存器结果写回临时槽
    private void saveTemp(IrModule.Arg arg, String reg) {
        sw(reg, frame.tempOffset(arg.temp), "$sp");
    }

    //获得对象的地址
    //分类
    //int g[3] = {10, 20, 30};    // 全局数组
    //
    //int first(int p[]) {        // p 是数组形参
    //    return p[0];            //first栈帧有一个地址槽，保存a的首地址
    //}
    //
    //int main() {
    //    int a[3] = {1, 2, 3};   // 局部数组   main的栈帧里有空间保存1.2.3
    //    printf("%d", first(a));
    //    return 0;
    //}
    private void address(IrModule.Arg arg, String reg) {
        if (arg.kind == IrModule.ArgKind.TEMP) {
            load(arg, reg);//结果等已经是地址,从临时槽读取地址即可
            return;
        }
        IrModule.Obj obj = arg.obj;
        if (obj.global) { //全局对象，通过标签取得地址
            text.append("  la ").append(reg).append(", ").append(obj.name).append("\n");
            return;
        }
        if (obj.isArray() && obj.symbol.isParam()) {
            // 数组形参，从自己槽里读出地址
            //数组形参的栈偏移只能找到存地址的槽
            //还必须读取一次，才能找到真正的数组
            lw(reg, frame.objectOffset(obj), "$sp");
        }
        else { // 普通局部对象的地址就是 sp + offset
            addiu(reg, "$sp", frame.objectOffset(obj));
        }
    }

    //根据操作数种类取值
    // IMM li;LABEL la; TEMP lw; OBJ
    //把 arg 代表的值放进寄存器 reg
    private void load(IrModule.Arg arg, String reg) {
        if (arg.kind == IrModule.ArgKind.IMM) {
            li(reg, arg.value);
        }
        else if (arg.kind == IrModule.ArgKind.LABEL) {
            text.append("  la ").append(reg).append(", ").append(arg.name).append("\n");
        }
        else if (arg.kind == IrModule.ArgKind.TEMP) {
            lw(reg, frame.tempOffset(arg.temp), "$sp");
        }
        else {
            IrModule.Obj obj = arg.obj;
            if (obj.isArray()) {
                address(arg, reg);//调用 address()取得首地址
            }
            else if (obj.global) {
                text.append("  la $t9, ").append(obj.name).append("\n");
                memory(obj.type == ValueType.CHAR ? "lbu" : "lw", reg, 0, "$t9");
            }
            else {
                memory(obj.type == ValueType.CHAR ? "lbu" : "lw", reg, frame.objectOffset(obj), "$sp");
            }
        }
    }

    //总入口
    //清空上次结果，重置补零编号，保存当前IR程序，按顺序生成
    public String generate(IrModule module) {
        text.setLength(0);
        zeroId = 0;
        this.module = module;
        data();
        text.append(".text\n");
        text.append(".globl main\n");
        text.append("  j main\n");
        for (IrModule.Fun fun : module.funcs) {
            emitFunction(fun);//逐个生成各个函数
        }
        return text.toString();
    }

    //生成全局对象和字符串
    private void data() {
        text.append(".data\n");
        for (IrModule.Obj obj : module.globals) {
            text.append("  .align 2\n");//4字节对齐
            text.append(obj.name).append(":\n");//_v0_a:

            for (int i = 0; i < obj.count; i++) {
                int value = i < obj.init.size() ? obj.init.get(i) : 0;
                text.append(obj.elementType() == ValueType.CHAR ? "  .byte " : "  .word ")
                        .append(value).append("\n");
            }
        }
        //.data
        //.align 2
        //_v0_a:
        //    .word 10
        //    .word 20
        //    .word 0
        //下面处理固定字符串
        for (IrModule.Str string : module.strings) {
            text.append(string.name).append(": .byte ");//_str_0: .byte
            for (int i = 0; i < string.text.length(); i++) {
                text.append((int) string.text.charAt(i)).append(", ");
            }
            text.append("0\n");
        }
        text.append("\n");
    }

    //生成一个函数
    private void emitFunction(IrModule.Fun fun) {
        function = fun;
        frame = new StackFrame(fun);//计算当前函数栈帧布局
        text.append(fun.name).append(":\n");
        addiu("$sp", "$sp", -frame.frameSize());//减小 $sp，申请本次调用的栈空间
        sw("$ra", frame.raOffset(), "$sp");//保存 $ra，记住返回到哪里
        loadParams();//接收参数
        for (IrModule.Ins ins : fun.code) {
            emitInstruction(ins);//逐条翻译IR
        }
        text.append("_return_").append(fun.name).append(":\n");

        lw("$ra", frame.raOffset(), "$sp");//恢复ra sp
        addiu("$sp", "$sp", frame.frameSize());
        if (fun.name.equals("main")) {
            li("$v0", 10);
            text.append("  syscall\n");
        }
        else {
            text.append("  jr $ra\n");
        }
    }

    //把实参复制到本函数的形参槽
    private void loadParams() {
        for (int i = 0; i < function.params.size(); i++) {
            IrModule.Obj param = function.params.get(i);
            lw("$t0", frame.frameSize() + i * 4, "$sp");
            memory(param.type == ValueType.CHAR ? "sb" : "sw", "$t0",
                    frame.objectOffset(param), "$sp");
        }
    }

    private void emitInstruction(IrModule.Ins ins) {
        switch (ins.op) {
            case LABEL:
                text.append(ins.a.name).append(":\n");
                break;
            case JUMP:
                text.append("  j ").append(ins.a.name).append("\n");
                break;
            case BRANCH:
                load(ins.a, "$t0");
                text.append("  bne $t0, $zero, ").append(ins.b.name).append("\n");
                break;
            case ADDRESS:
                address(ins.a, "$t0");
                saveTemp(ins.c, "$t0");
                break;
            case INDEX: // 计算数组元素首地址
                load(ins.a, "$t0");
                load(ins.b, "$t1");
                if (ins.c.type != ValueType.CHAR) {
                    text.append("  sll $t1, $t1, 2\n");
                }
                text.append("  addu $t0, $t0, $t1\n");
                saveTemp(ins.c, "$t0");
                break;
            case LOAD:
                address(ins.a, "$t0");
                memory(ins.c.type == ValueType.CHAR ? "lbu" : "lw",
                        "$t1", 0, "$t0");
                normalize("$t1", ins.c.type);
                saveTemp(ins.c, "$t1");
                break;
            case STORE:
                load(ins.a, "$t0");
                normalize("$t0", ins.c.type);
                address(ins.c, "$t1");
                memory(ins.c.type == ValueType.CHAR ? "sb" : "sw",
                        "$t0", 0, "$t1");
                break;
            case ZERO:
                zero(ins);
                break;
            case CAST:
                load(ins.a, "$t0");
                normalize("$t0", ins.c.type);
                saveTemp(ins.c, "$t0");
                break;
            case NEG:
                load(ins.a, "$t0");
                text.append("  subu $t0, $zero, $t0\n");
                normalize("$t0", ins.c.type);
                saveTemp(ins.c, "$t0");
                break;
            case NOT:
                load(ins.a, "$t0");
                text.append("  sltu $t0, $zero, $t0\n");//# 原值非零变成 1，零保持 0
                text.append("  xori $t0, $t0, 1\n");
                saveTemp(ins.c, "$t0");
                break;
            case ADD:
            case SUB:
            case MUL:
            case DIV:
            case MOD:
            case LT:
            case LE:
            case GT:
            case GE:
            case EQ:
            case NE:
                binary(ins);
                break;
            case SYSTEM:
                system(ins);
                break;
            case CALL:
                call(ins);
                break;
            case RETURN:
                if (ins.a != null) {
                    load(ins.a, "$v0");
                    normalize("$v0", function.type);
                }
                text.append("  j _return_").append(function.name).append("\n");
                break;
        }
    }

    //算数和比较
    private void binary(IrModule.Ins ins) {
        load(ins.a, "$t0");
        load(ins.b, "$t1");

        if (ins.op == IrModule.Op.ADD) {
            text.append("  addu $t0, $t0, $t1\n");
        }
        else if (ins.op == IrModule.Op.SUB) {
            text.append("  subu $t0, $t0, $t1\n");
        }
        else if (ins.op == IrModule.Op.MUL) {
            text.append("  mult $t0, $t1\n");
            text.append("  mflo $t0\n");
        }
        else if (ins.op == IrModule.Op.DIV) {
            text.append("  div $t0, $t1\n");
            text.append("  mflo $t0\n");
        }
        else if (ins.op == IrModule.Op.MOD) {
            text.append("  div $t0, $t1\n");
            text.append("  mfhi $t0\n");
        }
        else if (ins.op == IrModule.Op.LT) {
            text.append("  slt $t0, $t0, $t1\n");
        }
        else if (ins.op == IrModule.Op.GT) {
            text.append("  slt $t0, $t1, $t0\n");
        }
        else if (ins.op == IrModule.Op.LE) {
            text.append("  slt $t0, $t1, $t0\n");
            text.append("  xori $t0, $t0, 1\n");
        }
        else if (ins.op == IrModule.Op.GE) {
            text.append("  slt $t0, $t0, $t1\n");
            text.append("  xori $t0, $t0, 1\n");
        }
        else if (ins.op == IrModule.Op.EQ) {
            text.append("  subu $t0, $t0, $t1\n");
            text.append("  sltiu $t0, $t0, 1\n");
        }
        else {
            text.append("  subu $t0, $t0, $t1\n");
            text.append("  sltu $t0, $zero, $t0\n");
        }
        normalize("$t0", ins.c.type);
        saveTemp(ins.c, "$t0");
    }

    //数组补0
    private void zero(IrModule.Ins ins) {
        String loop = "_zero_" + zeroId++;
        String end = loop + "_end";

        load(ins.a, "$t0");//开始清0的地址
        load(ins.b, "$t1");//需要清0的元素数量
        text.append("  move $t2, $zero\n");
        text.append(loop).append(":\n");
        //loop：
        //    如果剩余数量为 0，跳到 end
        //    向当前地址写入 0
        //    地址向后移动一个元素
        //    剩余数量减 1
        //    跳回 loop
        //end：
        text.append("  beq $t1, $zero, ").append(end).append("\n");
        memory(ins.a.type == ValueType.CHAR ? "sb" : "sw", "$t2", 0, "$t0");
        addiu("$t0", "$t0", StackFrame.width(ins.a.type));
        addiu("$t1", "$t1", -1);
        text.append("  j ").append(loop).append("\n");
        text.append(end).append(":\n");
    }

    //系统调用
    private void system(IrModule.Ins ins) {
        int service = ins.a.value;
        //输出字符串
        //la $a0, _str_0    # 输出内容的地址
        //li $v0, 4        # 输出字符串
        //syscall
        if (service == 4 && !ins.args.isEmpty()
                && ins.args.get(0).kind == IrModule.ArgKind.LABEL) {
            text.append("  la $a0, ").append(ins.args.get(0).name).append("\n");
            li("$v0", 4);
            text.append("  syscall\n");
            return;
        }
        //get_string(s, 10); 第二个参数是缓冲区容量
        if (service == 8) {
            load(ins.args.get(1), "$a1");
        }
        //有参数，就把第一个参数放进 $a0
        if (!ins.args.isEmpty()) {
            load(ins.args.get(0), "$a0");
        }
        //不管 service 是 1、5、11、12，还是 4、8
        // 都会放入 $v0，再生成 syscall
        li("$v0", service);
        text.append("  syscall\n");

        if (ins.c != null) {
            normalize("$v0", ins.c.type);
            saveTemp(ins.c, "$v0");
        }
    }

    //生成用户函数调用
    private void call(IrModule.Ins ins) {
        //第一个参数 → 0($sp)
        //第二个参数 → 4($sp)
        //第三个参数 → 8($sp)
        //……
        for (int i = 0; i < ins.args.size(); i++) {
            load(ins.args.get(i), "$t0");
            sw("$t0", i * 4, "$sp");
        }
        text.append("  jal ").append(ins.a.name).append("\n");
        if (ins.c != null) {
            saveTemp(ins.c, "$v0");
        }
    }

}
