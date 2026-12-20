package midend.ir;

/*
定义一个 IR 模块长什么样
中端所有处理（生成、遍历、优化、翻译）共享
*/

/*
IrModule  整个程序
Obj       有存储空间的对象
Str       字符串常量
Fun       函数
- 形参
- 局部对象
- 指令 Ins
  - 操作码
  - 三个操作字段 Arg
  - 可选实参列表
*/

import frontend.semantic.ValueType;
import frontend.semantic.symbol.ObjectSymbol;

import java.util.ArrayList;
import java.util.List;

public class IrModule {
    // 全局变量、全局常量和 static 局部对象
    public final List<Obj> globals = new ArrayList<>();
    public final List<Str> strings = new ArrayList<>();//printf普通文本等字符串常量
    public final List<Fun> funcs = new ArrayList<>();//普通函数和 main

    //static表示创建一个 Obj，不需要先创建IrModule 实例
    public static class Obj {
        public final ObjectSymbol symbol;
        public final String name;
        public final ValueType type;
        public final int count;//数组为元素数量
        public final boolean global;//是否放数据段
        public final List<Integer> init;

        public Obj(ObjectSymbol symbol, String name, ValueType type, int count, boolean global, List<Integer> init) {
            this.symbol = symbol;
            this.name = name;
            this.type = type;
            this.count = count;
            this.global = global;
            this.init = new ArrayList<>(init);
        }

        public boolean isArray() {
            return type.isArray();
        }

        public ValueType elementType() {
            return isArray() ? type.getElement() : type;
        }
    }

    public static class Str {
        public final String name;
        public final String text;

        public Str(String name, String text) {
            this.name = name;//标签名
            this.text = text;//实际内容
        }
    }

    public enum ArgKind {
        IMM,OBJ,TEMP,LABEL;
        //立即数，对象，临时值比如%t0，标签
    }

    public static class Arg {//操作数信息
        public final ArgKind kind;
        public final ValueType type;

        public final int value;//IMM使用
        public final Obj obj;//OBJ适用
        public final int temp;//temp使用，表示函数临时编号
        public final String name;//lable使用

        private Arg(ArgKind kind, ValueType type, int value, Obj obj, int temp, String name) {
            this.kind = kind;
            this.type = type;
            this.value = value;
            this.obj = obj;
            this.temp = temp;
            this.name = name;
        }

        public static Arg imm(int value, ValueType type) {
            if (type == ValueType.CHAR) {
                value &= 255;
            }
            return new Arg(ArgKind.IMM, type, value, null, -1, null);
        }

        public static Arg obj(Obj obj){
            return new Arg(ArgKind.OBJ, obj.type, 0, obj, -1, null);
        }

        public static Arg temp(int id, ValueType type) {
            return new Arg(ArgKind.TEMP, type, 0, null, id, null);
        }

        public static Arg label(String name) {
            return new Arg(ArgKind.LABEL, ValueType.VOID, 0, null ,-1, name);
        }

        public boolean isArray() {
            return type.isArray();
        }

        //默认继承Object类
        @Override
        public String toString() {
            if (kind == ArgKind.IMM) {
                return Integer.toString(value);
            }
            if (kind == ArgKind.OBJ) {
                return obj.name;
            }
            if (kind == ArgKind.TEMP) {
                return "%t" + temp;
            }
            return name;
        }
    }

    public enum Op {
        LABEL, JUMP, BRANCH,

        LOAD, STORE,
        ADDRESS, INDEX,
        ZERO,

        CAST,
        NEG, NOT,
        ADD, SUB, MUL, DIV, MOD,

        LT, LE, GT, GE, EQ, NE,

        CALL, SYSTEM, RETURN
    }

    //一个ins一条IR指令
    public static class Ins {
        public final Op op;
        public final Arg a;
        public final Arg b;
        public final Arg c;
        public  final List<Arg> args;//call system额外参数列表
        public Ins(Op op, Arg a, Arg b, Arg c) {
            this(op,a,b,c,List.of());
        }

        public Ins(Op op, Arg a, Arg b, Arg c, List<Arg> args) {
            this.op = op;
            this.a = a;
            this.b = b;
            this.c = c;
            this.args = new ArrayList<>(args);
        }
    }

    public static class Fun {
        public final String name;
        public final ValueType type;
        public final List<Obj> params = new ArrayList<>();//形参
        public final List<Obj> locals = new ArrayList<>();//形参需要的本地存储
        public final List<Ins> code = new ArrayList<>();//按执行顺序排列的指令

        public int tempCount;//当前函数分配多少临时值
        public int maxArgs;//函数所有调用最多需要多少实参

        public Fun(String name, ValueType type) {
            this.name = name;
            this.type = type;
        }
    }
}
