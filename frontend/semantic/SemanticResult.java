package frontend.semantic;

//保存整个程序语义分析结果

import frontend.ast.AstNode;
import frontend.semantic.symbol.Scope;
import frontend.semantic.symbol.Symbol;
import frontend.semantic.symbol.SymbolTable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class SemanticResult {
    private final List<Scope> scopes;
    private final Map<AstNode, Symbol> symbols;
    private final Map<AstNode, ExprInfo> exps;

    public SemanticResult(List<Scope> scopes) {
        this.scopes = scopes;
        this.symbols = new HashMap<>();
        this.exps = new HashMap<>();
    }

    public List<Scope> getScopes() {
        return scopes;
    }

    public void setSymbol(AstNode node, Symbol symbol) {
        symbols.put(node,symbol);
    }

    public Symbol getSymbol(AstNode node) {
        return symbols.get(node);
    }

    public void setExps(AstNode node, ExprInfo info) {
        exps.put(node, info);
    }

    public ExprInfo getExp(AstNode node) {
        return exps.get(node);
    }
}
