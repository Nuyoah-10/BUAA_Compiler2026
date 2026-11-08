package frontend.semantic;

//提前保存运行时库函数的名字

import frontend.semantic.symbol.FunctionSymbol;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class BuiltinFunctions {
    private final Map<String, FunctionSymbol> functions;

    public BuiltinFunctions() {
        this.functions = new HashMap<>();
        add("get_int",ValueType.INT, List.of());
        add("get_char", ValueType.CHAR, List.of());
        add("get_string",ValueType.VOID,List.of(ValueType.CHAR_ARRAY,ValueType.INT));
        add("put_int",ValueType.VOID,List.of(ValueType.INT));
        add("put_char",ValueType.VOID,List.of(ValueType.CHAR));
        add("put_string",ValueType.VOID, List.of(ValueType.CHAR_ARRAY));
        add("put_str",ValueType.VOID,List.of(ValueType.CHAR_ARRAY));
    }

    private void add(String name, ValueType type, List<ValueType> params) {
        functions.put(name, new FunctionSymbol(name, type, 0, params));
    }

    public FunctionSymbol getFunction(String name) {
        return functions.get(name);
    }

}
