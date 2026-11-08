package frontend.semantic.symbol;
import frontend.semantic.ValueType;

//表示变量 常量 数组 和形参
public class ObjectSymbol extends Symbol{
    private final boolean isConst;
    private final boolean isStatic;
    private final boolean isParam;

    public ObjectSymbol(String name, ValueType type, int line, boolean isConst, boolean isStatic, boolean isParam) {
        super(name, type, line);
        this.isConst = isConst;
        this.isStatic = isStatic;
        this.isParam = isParam;
    }

    public boolean isConst() {
        return isConst;
    }

    public boolean isStatic() {
        return isStatic;
    }

    public boolean isParam() {
        return isParam;
    }

    @Override
    public String getTypeName() {
        if (isConst) {
            return "Const" + getType().getName();
        }
        if (isStatic) {
            return "Static" + getType().getName();
        }
        return getType().getName();
    }
}
