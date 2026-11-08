package frontend.semantic.symbol;

//管理所有作用域，记录当前分析到哪一层

import java.util.ArrayList;
import java.util.List;

public class SymbolTable {
    private final List<Scope> scopes;
    private Scope current;

    public SymbolTable() {
        this.scopes = new ArrayList<>();
        enterScope();
    }

    public void enterScope() {
        current = new Scope(scopes.size() + 1, current);
        scopes.add(current);
    }

    public void exitScope() {
        current = current.getParent();
    }

    public boolean define(Symbol symbol) {
        symbol.setScope(current.getId());
        return current.addSymbol(symbol);
    }

    public Symbol lookupCurrent(String name) {
        return current.getSymbol(name);
    }

    public Symbol lookup(String name) {
        Scope scope = current;
        while (scope != null) {
            Symbol symbol = scope.getSymbol(name);
            if (symbol != null) {
                return symbol;
            }
            scope = scope.getParent();
        }
        return null;
    }

    public List<Scope> getScopes() {
        return scopes;
    }

}
