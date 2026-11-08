package frontend.semantic;
//真正完成语义分析

import error.ErrorRecorder;
import frontend.ast.AstNode;
import frontend.ast.BranchNode;
import frontend.ast.TokenNode;
import frontend.ast.nodes.CompUnitNode;
import frontend.ast.nodes.LValNode;
import frontend.ast.nodes.StmtKind;
import frontend.ast.nodes.StmtNode;
import frontend.lexer.Token;
import frontend.lexer.TokenType;
import frontend.semantic.symbol.FunctionSymbol;
import frontend.semantic.symbol.ObjectSymbol;
import frontend.semantic.symbol.Symbol;
import frontend.semantic.symbol.SymbolTable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class SemanticAnalyzer {
    private final ErrorRecorder errorRecorder;
    private final SymbolTable table;
    private final BuiltinFunctions builtins;
    private final SemanticResult result;
    private ValueType returnType;//保存当前分析的函数要求返回的类型
    private int loopDepth;//continue必须在循环内部
    private int switchDepth;

    public SemanticAnalyzer(ErrorRecorder errorRecorder) {
        this.errorRecorder = errorRecorder;
        this.table = new SymbolTable();
        this.builtins = new BuiltinFunctions();

        this.result = new SemanticResult(table.getScopes());
        this.returnType = ValueType.VOID;
    }

    public SemanticResult analyze(CompUnitNode root) {
        visit(root);
        return result;
    }

    private void visit(BranchNode node) {
        String name = node.getName();
        if (name.equals("ConstDecl") || name.equals("VarDecl")) {
            visitDecl(node);
        }
        else if (name.equals("FuncDef") || name.equals("MainFuncDef")) {
            visitFunc(node);
        }
        else if (node instanceof StmtNode) {
            visitStmt((StmtNode) node);
        }
        else {
            //CompUnit、Decl、Block、BlockItem 等结构节点
            for (AstNode child : node.getChildren()) {
                if (child instanceof BranchNode) {
                    visit((BranchNode) child);
                }
            }
        }
    }

    private void visitDecl(BranchNode node) {
        ValueType type = getType(node.getChild("BType"));
        boolean isConst = node.getName().equals("ConstDecl");
        boolean isStatic = node.getToken(TokenType.STATICTK) != null;
        String name = isConst ? "ConstDef" : "VarDef";
        for (BranchNode def : node.getNodes(name)) {
            visitDef(def, type, isConst, isStatic);//对每个定义分别处理
        }
    }

    private void visitDef(BranchNode node, ValueType type, boolean isConst, boolean isStatic) {
        Token ident = node.getToken(TokenType.IDENFR);
        BranchNode size = node.getChild("ConstExp");
        if (size != null) { //当前定义是数组
            ExprInfo info = analyzeExp(size);
            checkType(ValueType.INT, info.getType(), size.getLine());
            type = type.toArray();
        }
        ObjectSymbol symbol = new ObjectSymbol(ident.getOrigin(), type, ident.getLine(), isConst, isStatic, false);
        define(node, symbol);
        BranchNode init = node.getChild(isConst ? "ConstInitVal":"InitVal");
        if (init != null) { //变量可以没有初值
            visitInit(init, type);
        }
    }

    private void visitInit(BranchNode node, ValueType type) {
        Token string = node.getToken(TokenType.STRCON);//字符串不能走analyzeExp，单独处理一下
        if (string != null) {
            checkType(ValueType.CHAR_ARRAY, type, string.getLine());
            return;
        }
        ValueType valueType = type.isArray() ? type.getElement() : type;
        for (AstNode child : node.getChildren()) {
            if (child instanceof BranchNode) {
                BranchNode exp = (BranchNode) child;
                ExprInfo info = analyzeExp(exp);
                checkType(valueType, info.getType(), exp.getLine());
            }
        }
    }

    private void visitFunc(BranchNode node){
        boolean isMain = node.getName().equals("MainFuncDef");
        returnType = isMain ? ValueType.INT : getType(node.getChild("FuncType"));
        List<BranchNode> params = new ArrayList<>();
        BranchNode paramList = node.getChild("FuncFParams");
        if (paramList != null) {
            params = paramList.getNodes("FuncFParam");
        }
        if (!isMain) {//main不能被调用，不需要作为函数符号登记
            Token ident = node.getToken(TokenType.IDENFR);
            List<ValueType> types = new ArrayList<>();//params
            for (BranchNode param : params) {
                types.add(getParamType(param));
            }
            FunctionSymbol symbol = new FunctionSymbol(ident.getOrigin(), returnType, ident.getLine(), types);
            define(node, symbol);
        }
        //开始开作用域，登记形参
        table.enterScope();
        for (BranchNode param : params) {
            Token ident = param.getToken(TokenType.IDENFR);
            ObjectSymbol symbol = new ObjectSymbol(ident.getOrigin(), getParamType(param), ident.getLine(), false, false, true);
            define(param, symbol);
        }
        BranchNode block = node.getChild("Block");
        visit(block);

        if (returnType != ValueType.VOID) {
            List<BranchNode> items = block.getNodes("BlockItem");
            StmtNode last = null;
            if (!items.isEmpty()) {
                last = (StmtNode) items.get(items.size() - 1).getChild("Stmt");
            }
            if ((last == null) || (last.getKind() != StmtKind.RETURN)) {
                errorRecorder.report(block.getToken(TokenType.RBRACE).getLine(),'g');
            }// }
        }
        table.exitScope();
        returnType = ValueType.VOID;
    }

    private void visitStmt(StmtNode node) {
        switch (node.getKind()) {
            case ASSIGN :
                visitAssign(node);
                break;
            case EXPRESSION:
                analyzeExp(node.getChild("Exp"));
                break;
            case BLOCK:
                table.enterScope();
                visit(node.getChild("Block"));
                table.exitScope();
                break;
            case IF :
                analyzeExp(node.getChild("Cond"));
                for (BranchNode stmt : node.getNodes("Stmt")) {
                    visit(stmt);
                }
                break;
            case WHILE:
                analyzeExp(node.getChild("Cond"));
                loopDepth++;
                visit(node.getChild("Stmt"));
                loopDepth--;
                break;
            case SWITCH:
                visitSwitch(node);
                break;
            case BREAK:
                if (loopDepth == 0 && switchDepth == 0) {
                    errorRecorder.report(node.getLine(), 'm');
                }
                break;
            case CONTINUE:
                if (loopDepth == 0) {
                    errorRecorder.report(node.getLine(),'m');
                }
                break;
            case RETURN:
                visitReturn(node);
                break;
            case PRINTF:
                visitPrintf(node);
                break;
            case EMPTY:
                break;
        }
    }

    private void visitAssign(BranchNode node) {
        ExprInfo left = analyzeExp(node.getChild("LVal"));
        if ((left.getSymbol() != null) && (left.getSymbol().isConst())) {
            errorRecorder.report(node.getLine(), 'h');
        }//左边是常量的话就报错
        ExprInfo right = analyzeExp(node.getChild("Exp"));
        ValueType a = left.getType();
        ValueType b = right.getType();
        if (a != ValueType.ERROR && b != ValueType.ERROR) {
            //要求左边是基本值，否则可能是数组
            if (!a.isBase() || a != b) {
                errorRecorder.report(node.getToken(TokenType.ASSIGN).getLine(),'e');
            }
        }
    }

    private void visitReturn(BranchNode node) {
        BranchNode exp = node.getChild("Exp");
        if (exp == null) {
            if (returnType != ValueType.VOID) {
                errorRecorder.report(node.getLine(),'e');
            }
            return;
        }
        if (returnType == ValueType.VOID) {
            errorRecorder.report(node.getLine(),'f');
        }
        //返回形式有错误也检查表达式
        ExprInfo info = analyzeExp(exp);
        if (returnType != ValueType.VOID) {
            checkType(returnType, info.getType(), node.getLine());
        }
    }

    //'switch' '(' Exp ')' '{' { CaseStmt } '}'
    //CaseStmt → 'case' Number ':' { Stmt } | 'default' ':' { Stmt }
    private void visitSwitch(BranchNode node) {
        BranchNode exp = node.getChild("Exp");
        ValueType type = analyzeExp(exp).getType();
        if ((type != ValueType.ERROR) && (!type.isBase())) {
            errorRecorder.report(exp.getLine(),'e');
            type = ValueType.ERROR;
        }
        Set<String> values = new HashSet<>();//记录case值，自动去重
        boolean hasDefault = false;
        switchDepth++;
        for (BranchNode item : node.getNodes("CaseStmt")) {
            Token token = item.getToken(TokenType.CASETK);
            if (token != null) {
                BranchNode number = item.getChild("Number");
                ValueType caseType = analyzeExp(number).getType();
                checkType(type, caseType, number.getLine());
                //取第一个token
                Token value = ((TokenNode) number.getChildren().get(0)).getToken();
                if (!values.add(value.getValue().toString())) {
                    errorRecorder.report(token.getLine(), 'n');//case重复
                }
            }
            else {//default
                token = item.getToken(TokenType.DEFAULTTK);
                if (hasDefault) {
                    errorRecorder.report(token.getLine(), 'n');
                }
                hasDefault = true;
            }
            for (BranchNode stmt:item.getNodes("Stmt")) {
                visit(stmt);//所有分支都检查
            }
        }
        switchDepth--;
    }

    private void visitPrintf(BranchNode node) {
        String format = node.getToken(TokenType.STRCON).getOrigin();
        List<ValueType> types = new ArrayList<>();//存每个实参的类型，INT,CHAR
        for (int i = 0; i <format.length()-1; i++) {
            if (format.charAt(i) == '%') {
                char ch = format.charAt(i+1);
                if (ch == 'd') {
                    types.add(ValueType.INT);
                }
                else if (ch == 'c') {
                    types.add(ValueType.CHAR);
                }
                else if (ch == 's') {
                    types.add(ValueType.CHAR_ARRAY);
                }
                i++;//跳过处理过的d c s
            }
        }
        List<ExprInfo> args = new ArrayList<>();
        for (BranchNode exp : node.getNodes("Exp")) {
            args.add(analyzeExp(exp));
        }
        if (types.size() != args.size()) {
            errorRecorder.report(node.getLine(), 'l');
            return;
        }
        for (int i = 0; i < types.size(); i++) {
            checkType(types.get(i), args.get(i).getType(), node.getLine());
        }
    }

    //所有表达式共用，结果返回给父节点
    private ExprInfo analyzeExp(BranchNode node) {
        ExprInfo info;
        String name = node.getName();
        if (name.equals("LVal")) {
            info = analyzeLVal(node);
        }
        else if (name.equals("Number")) {
            ValueType type = node.getToken(TokenType.INTCON) != null ? ValueType.INT : ValueType.CHAR;
            info = new ExprInfo(type);
        }
        else if (name.equals("UnaryExp")) {
            info = analyzeUnary(node);
        }
        else if (name.equals("PrimaryExp")) {//PrimaryExp → '(' Exp ')' | LVal | Number
            BranchNode exp = node.getChild("Exp");
            if (exp == null) {
                exp = node.getChild("LVal");
            }
            if (exp == null) {
                exp = node.getChild("Number");
            }
            info = analyzeExp(exp);
        }
        else { //剩下的单层包装 或者 二元运算
            List<AstNode> children = node.getChildren();
            ExprInfo left = analyzeExp((BranchNode) children.get(0));
            if (children.size() == 3) {
                Token op = ((TokenNode)children.get(1)).getToken();
                ExprInfo right = analyzeExp((BranchNode) children.get(2));
                info = analyzeBinary(left, right, op);
            }
            else {
                info = left;
            }

            if (name.equals("Cond") || name.equals("LAndExp") || name.equals("LOrExp")) {
                ValueType type = info.getType();
                if (type != ValueType.ERROR) {
                    if (type.isBase()) {//是int或char基本类型
                        info = new ExprInfo(ValueType.INT);
                    }
                    else {
                        errorRecorder.report(node.getLine(), 'e');
                        info = new ExprInfo(ValueType.ERROR);
                    }
                }
            }
        }
        result.setExps(node, info);
        return info;
    }

    //LVal → IDENFR | Ident ['[' Exp ']']
    private ExprInfo analyzeLVal(BranchNode node) {
        Token ident = node.getToken(TokenType.IDENFR);
        Symbol symbol = table.lookup(ident.getOrigin());
        if (symbol == null) {//类型误用
            symbol = builtins.getFunction(ident.getOrigin());
        }
        if (symbol == null) {
            errorRecorder.report(ident.getLine(),'c');
        }
        else {
            result.setSymbol(node, symbol);
            if (!(symbol instanceof ObjectSymbol)) {//检查是否是对象符号
                errorRecorder.report(ident.getLine(),'e');
            }
        }
        //处理下标表达式,对象名出错也检查
        BranchNode index = node.getChild("Exp");
        ValueType indexType = ValueType.INT;
        if (index != null) {
            indexType = analyzeExp(index).getType();
            checkType(ValueType.INT, indexType, index.getLine());
        }
        if (!(symbol instanceof ObjectSymbol)) {
            return new ExprInfo(ValueType.ERROR);
        }

        ObjectSymbol object = (ObjectSymbol) symbol;
        ValueType type = object.getType();
        if (index != null) {
            if (!type.isArray()) {
                errorRecorder.report(ident.getLine(),'e');
                return new ExprInfo(ValueType.ERROR, object);
            }
            if (indexType != ValueType.INT) {
                return new ExprInfo(ValueType.ERROR, object);//前面加过error了
            }
            type = type.getElement();
        }
        return new ExprInfo(type,object);
    }

    //UnaryExp → PrimaryExp | Ident '(' [FuncRParams] ')' | UnaryOp UnaryExp |
    //'(' BType ')' UnaryExp
    private ExprInfo analyzeUnary(BranchNode node) {
        if (node.getToken(TokenType.IDENFR) != null) {
            return analyzeCall(node);//函数调用
        }
        BranchNode primary = node.getChild("PrimaryExp");
        if (primary != null) {
            return analyzeExp(primary);
        }
        //剩下UnaryOp UnaryExp | '(' BType ')' UnaryExp
        ExprInfo info = analyzeExp(node.getChild("UnaryExp"));
        ValueType type = info.getType();

        if (type == ValueType.ERROR) {
            return info;
        }
        BranchNode cast = node.getChild("BType");//显式转换
        if (!type.isBase()) {
            errorRecorder.report(node.getLine(),'e');
            return new ExprInfo(ValueType.ERROR);
        }
        if (cast != null) {
            return new ExprInfo(getType(cast));
        }
        BranchNode op = node.getChild("UnaryOp");

        if (op.getToken(TokenType.NOT) != null) {
            return new ExprInfo(ValueType.INT);
        }
        return new ExprInfo(type);//正负号保持类型
    }

    private ExprInfo analyzeCall(BranchNode node) {
        Token ident = node.getToken(TokenType.IDENFR);
        Symbol symbol = table.lookup(ident.getOrigin());
        if (symbol == null) {
            symbol = builtins.getFunction(ident.getOrigin());
        }
        if (symbol == null) {
            errorRecorder.report(ident.getLine(),'c');
        }
        else {
            result.setSymbol(node, symbol);
            if (!(symbol instanceof FunctionSymbol)) {
                errorRecorder.report(ident.getLine(),'e');
            }
        }
        List<ExprInfo> args = new ArrayList<>();
        BranchNode params = node.getChild("FuncRParams");
        if (params != null) {
            for (BranchNode exp : params.getNodes("Exp")) {
                args.add(analyzeExp(exp));
            }
        }
        //实参都检查完
        if (!(symbol instanceof FunctionSymbol)) {
            return new ExprInfo(ValueType.ERROR);
        }
        FunctionSymbol function = (FunctionSymbol) symbol;
        List<ValueType> types = function.getParams();

        if (types.size() != args.size()) {
            errorRecorder.report(ident.getLine(),'d');
            return new ExprInfo(ValueType.ERROR);
        }
        boolean valid = true;
        for (int i = 0; i < types.size(); i++) {
            ValueType type = args.get(i).getType();
            checkType(types.get(i),type,ident.getLine());
            if (type == ValueType.ERROR || type != types.get(i)) {
                valid = false;
            }
        }
        return new ExprInfo(valid ? function.getType() : ValueType.ERROR);
    }

    //分析二元运算
    private ExprInfo analyzeBinary(ExprInfo left, ExprInfo right, Token op) {
        ValueType a = left.getType();
        ValueType b = right.getType();
        if (a == ValueType.ERROR || b == ValueType.ERROR) {
            return new ExprInfo(ValueType.ERROR);
        }
        boolean logic = op.is(TokenType.AND) || op.is(TokenType.OR);
        if (!a.isBase() || !b.isBase() || (!logic && a!=b)) {
            errorRecorder.report(op.getLine(),'e');
            return new ExprInfo(ValueType.ERROR);
        }
        TokenType type = op.getType();

        if (logic || type == TokenType.LSS || type == TokenType.LEQ
                || type == TokenType.GRE || type == TokenType.GEQ
                || type == TokenType.EQL || type == TokenType.NEQ) {
            return new ExprInfo(ValueType.INT);
        }
        return new ExprInfo(a);
    }

    private ValueType getParamType(BranchNode node) {
        ValueType type = getType(node.getChild("BType"));
        if (node.getToken(TokenType.LBRACK) != null) {//[
            type = type.toArray();
        }
        return type;//得出函数一个形参的类型
    }

    private void define(BranchNode node, Symbol symbol) {
        if (!table.define(symbol)) {
            errorRecorder.report(symbol.getLine(), 'b');
        }
        result.setSymbol(node, symbol);//保存当前定义节点对应的符号
    }


    private void checkType(ValueType a, ValueType b, int line) {
        //单纯比较两个已知类型是否一致
        if (a != ValueType.ERROR && b!= ValueType.ERROR && a != b) {
            errorRecorder.report(line, 'e');
        }
    }
    //从Btype或者FuncType节点读基本类型
    private ValueType getType(BranchNode node) {
        if (node.getToken(TokenType.CHARTK) != null) {
            return ValueType.CHAR;
        }
        if (node.getToken(TokenType.VOIDTK) != null) {
            return ValueType.VOID;
        }
        return ValueType.INT;
    }

}
