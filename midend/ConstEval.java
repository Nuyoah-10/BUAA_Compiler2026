package midend;

import frontend.ast.AstNode;
import frontend.ast.BranchNode;
import frontend.ast.TokenNode;
import frontend.lexer.Token;
import frontend.lexer.TokenType;
import frontend.semantic.SemanticResult;
import frontend.semantic.ValueType;
import frontend.semantic.symbol.Symbol;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

//处理编译器必须做的事
//常量初值，全局初值，数组长度
public class ConstEval {
    private final SemanticResult sem;
    private final Map<Symbol, List<Integer>> values = new HashMap<>();

    public ConstEval(SemanticResult sem) {
        this.sem = sem;
    }

    public void save(Symbol symbol, List<Integer> value) {
        values.put(symbol,List.copyOf(value));
    }

    public int eval(BranchNode node) {
        String name = node.getName();
        int result;
        if (name.equals("Number")) {
            result = number(node);
        }
        else if (name.equals("LVal")) {
            result = lval(node);
        }
        else if (name.equals("PrimaryExp")) {
            result = eval(primary(node));
        }
        else if (name.equals("UnaryExp")) {
            result = unary(node);
        }
        else {
            // Exp、ConstExp 等单层包装，以及 AddExp、MulExp
            result = binary(node);
        }
        if (sem.getExp(node) != null && sem.getExp(node).getType() == ValueType.CHAR) {
            result &= 255;
        }
        return result;
    }

    //求出一个常量或数组元素的值 n,a[1]
    private int lval(BranchNode node) {
        Symbol symbol = sem.getSymbol(node);
        List<Integer> list = values.get(symbol);

        if (list == null) {
            throw new IllegalStateException("constant value not found");
        }

        BranchNode index = node.getChild("Exp");
        if (index == null) {//有没有下标表达式
            return list.get(0);
        }

        int position = eval(index);//先递归计算下标
        if (position < 0 || position >= list.size()) {
            return 0;
        }
        return list.get(position);
    }

    //计算常量表达式中的一元表达式，-3,!0,(char)258
    private int unary(BranchNode node) {
        BranchNode primary = node.getChild("PrimaryExp");
        if (primary != null) { //基本表达式直接计算
            return eval(primary);
        }

        BranchNode valueNode = node.getChild("UnaryExp");
        int value = eval(valueNode);//先算出里面的值 (char)(25+36)

        BranchNode cast = node.getChild("BType");
        if (cast != null) {//有则是(int)或者(char)转换
            ValueType type = cast.getToken(TokenType.CHARTK) == null ? ValueType.INT : ValueType.CHAR;
            return type == ValueType.CHAR ? value & 255 : value;
        }
        //不转换就处理一元运算符
        BranchNode op = node.getChild("UnaryOp");
        if (op == null) { //没运算符直接返回
            return value;
        }
        TokenType type = token(op, 0);
        if (type == TokenType.PLUS) {
            return value;
        }
        if (type == TokenType.MINU) {
            return -value;
        }
        return value == 0 ? 1 : 0;
    }

    private int binary(BranchNode node) {
        List<AstNode> children = node.getChildren();
        int left = eval((BranchNode) children.get(0));
        if (children.size() == 1) { //只有一个孩子直接返回
            return left;
        }

        TokenType op = ((TokenNode) children.get(1)).getToken().getType();
        int right = eval((BranchNode) children.get(2));
        if (op == TokenType.PLUS) {
            return left + right;
        }
        if (op == TokenType.MINU) {
            return left - right;
        }
        if (op == TokenType.MULT) {
            return left * right;
        }
        if (op == TokenType.DIV) {
            return left / right;
        }
        if (op == TokenType.MOD) {
            return left % right;
        }
        throw new IllegalStateException("invalid constant operator");
    }

    private int number(BranchNode node) {
        Token token = ((TokenNode) node.getChildren().get(0)).getToken();
        return ((Number) token.getValue()).intValue();
    }

    //从PrimaryExp 找出真正需要计算的子节点
    // PrimaryExp → '(' Exp ')' | LVal | Number
    private BranchNode primary(BranchNode node) {
        BranchNode exp = node.getChild("Exp");
        if (exp != null) {
            return exp;
        }
        BranchNode lval = node.getChild("LVal");
        if (lval != null) {
            return lval;
        }
        return node.getChild("Number");
    }


    private TokenType token(BranchNode node, int index) {
        return ((TokenNode) node.getChildren().get(index)).getToken().getType();
    }
}
