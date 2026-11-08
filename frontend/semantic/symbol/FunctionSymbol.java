package frontend.semantic.symbol;
//函数定义 保存函数调用需要检查的东西

import frontend.semantic.ValueType;
import java.util.List;

//不保存形参名字，调用检查不关心
// 形参自己的名字，后面 ObjectSymbol 放进函数作用域

public class FunctionSymbol extends Symbol{
    private final List<ValueType> params;

    public FunctionSymbol(String name, ValueType type, int line, List<ValueType> params) {
        super(name, type, line);
        this.params = params;
    }

    public List<ValueType> getParams() {
        return params;
    }

    @Override
    public String getTypeName() {
        return getType().getName() + "Func";
    }

}
