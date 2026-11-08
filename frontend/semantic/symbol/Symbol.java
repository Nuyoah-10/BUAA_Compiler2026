//表示程序里的一个定义 父类
//Symbol是定义 SymbolTable是定义表

package frontend.semantic.symbol;

import frontend.semantic.ValueType;

public abstract class Symbol {
    private final String name;
    private final ValueType type;
    private final int line;
    private int scope;//作用域编号
    public Symbol (String name, ValueType type, int line) {
        this.name = name;
        this.type = type;
        this.line = line;
    }

    public String getName() {
        return name;
    }

    public ValueType getType() {
        return type;
    }

    public int getLine() {
        return line;
    }

    public int getScope() {
        return scope;
    }

    public void setScope(int scope) {
        this.scope = scope;
    }

    public abstract String getTypeName();

    public String toOutput() {
        return scope + " " + name + " " + getTypeName();
    }
}

