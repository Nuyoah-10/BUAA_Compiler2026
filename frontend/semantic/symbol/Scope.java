package frontend.semantic.symbol;

//表示一层作用域

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

public class Scope {
    private final int id;
    private final Scope parent;
    private final Map<String, Symbol> symbols;

    public Scope(int id, Scope parent) {
        this.id = id;
        this.parent = parent;
        this.symbols = new LinkedHashMap<>();
    }

    public int getId() {
        return id;
    }

    public Scope getParent() {
        return parent;
    }

    public Symbol getSymbol(String name) {
        return symbols.get(name);
    }

    public boolean addSymbol(Symbol symbol) {
        if (symbols.containsKey(symbol.getName())) {
            return false;
        }//键是名字，值是符号
        symbols.put(symbol.getName(),symbol);
        return true;
    }

    public Collection<Symbol> getSymbols() {
        return symbols.values();
    }

}
