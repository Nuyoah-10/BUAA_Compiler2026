package frontend.semantic;

//分析一个表达式后得到的信息

import frontend.semantic.symbol.ObjectSymbol;

public class ExprInfo {
    private final ValueType type;//表达式的类型
    private final ObjectSymbol symbol;//关联的对象符号

    public ExprInfo(ValueType type) {
        this(type, null);
    }

    public ExprInfo(ValueType type, ObjectSymbol symbol) {
        this.type = type;
        this.symbol = symbol;
    }

    public ValueType getType() {
        return type;
    }

    public ObjectSymbol getSymbol() {
        return symbol;
    }
}
