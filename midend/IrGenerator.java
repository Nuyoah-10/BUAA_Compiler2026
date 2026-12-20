package midend;

//接收AST和SemanticResult
//输出IrModule

import frontend.ast.AstNode;
import frontend.ast.BranchNode;
import frontend.ast.nodes.CompUnitNode;
import frontend.ast.nodes.StmtKind;
import frontend.ast.nodes.StmtNode;
import frontend.lexer.Token;
import frontend.lexer.TokenType;
import frontend.semantic.ExprInfo;
import frontend.semantic.SemanticResult;
import frontend.semantic.ValueType;
import frontend.semantic.symbol.FunctionSymbol;
import frontend.semantic.symbol.ObjectSymbol;
import midend.ir.IrModule;

import java.util.*;

public class IrGenerator {
    private final SemanticResult sem;
    private final ConstEval constants;//算好的编译期的值
    private final IrModule module = new IrModule();//正在生成的整个IR程序
    // 同名变量各自对应独立存储
    private final Map<ObjectSymbol, IrModule.Obj> objects = new HashMap<>();//ObjectSymbol → IR Obj 的对应关系
    private final Deque<IrModule.Arg> breakLabels = new ArrayDeque<>();
    private final Deque<IrModule.Arg> continueLabels = new ArrayDeque<>();
    private IrModule.Fun current;//当前正在生成的函数
    private int tempId;
    private int labelId;
    private int objectId;
    private int stringId;

    public IrGenerator(SemanticResult sem) {
        this.sem = sem;
        this.constants = new ConstEval(sem);
    }

    private void emit(IrModule.Op op, IrModule.Arg a, IrModule.Arg b, IrModule.Arg c) {
        emit(op, a, b, c, List.of());
    }

    private void emit(IrModule.Op op, IrModule.Arg a, IrModule.Arg b, IrModule.Arg c, List<IrModule.Arg> args) {
        current.code.add(new IrModule.Ins(op, a, b, c, args));
    }

    private IrModule.Arg temp(ValueType type) {//创建临时操作数
        return IrModule.Arg.temp(tempId++, type);
    }

    private IrModule.Arg label() {//标签操作数
        return IrModule.Arg.label("_L" + labelId++);
    }

    private void mark(IrModule.Arg label) {//当前位置反标签
        emit(IrModule.Op.LABEL, label, null, null);
    }

    private void jump(IrModule.Arg label) {
        emit(IrModule.Op.JUMP, label, null, null);
    }

    private IrModule.Arg unary(IrModule.Op op, IrModule.Arg value, ValueType type) {
        IrModule.Arg result = temp(type);
        emit(op, value, null, result);
        return result;//创建单输入指令 比如(NEG, 3, _, %t0)
    }

    private IrModule.Arg binary(IrModule.Op op, IrModule.Arg left, IrModule.Arg right, ValueType type) {
        IrModule.Arg result = temp(type);
        emit(op, left, right, result);
        return result; //处理两个输入
    }

    private void emitStore(IrModule.Arg value, IrModule.Arg address) {
        emit(IrModule.Op.STORE, value, null, address);
    }

    private void emitSystem(int service, List<IrModule.Arg> args, IrModule.Arg result) {
        emit(IrModule.Op.SYSTEM, IrModule.Arg.imm(service, ValueType.INT),
                null, result, args);
    }//比如输出42，(SYSTEM, 1, _, _, [42])

    //创建存储对象
    //比如不同域的同名变量，可能对应_v0_x，_v1_x
    //不计算栈上偏移，留给StackFrame计算
    private IrModule.Obj newObject(ObjectSymbol symbol, int count, boolean global) {
        //count，数组为数组长度
        String name = "_v" + objectId++ + "_" + symbol.getName();

        IrModule.Obj obj = new IrModule.Obj(symbol, name, symbol.getType(),
                count, global, new ArrayList<>());
        objects.put(symbol, obj);
        if (!global && current != null) { //局部存储且正在处理
            current.locals.add(obj);//name加入当前函数的局部对象列表，等待StackFrame分配栈空间
        }
        return obj;
    }

    private IrModule.Obj createLocal(ObjectSymbol symbol, int count) {
        return newObject(symbol, count, false);
    }

    //地址计算
    private IrModule.Arg address(BranchNode node) {
        ObjectSymbol symbol = (ObjectSymbol) sem.getSymbol(node);
        IrModule.Obj obj = objects.get(symbol);

        if (obj == null) {
            throw new IllegalStateException("object not found");
        }
        BranchNode index = node.getChild("Exp");
        if (index == null) { //是否有下标表达式
            return IrModule.Arg.obj(obj);
        }
        return index(addressOf(obj), expr(index));
        //addressof生成数组首地址，expr生成下标值，index计算最终地址
    }

    private IrModule.Arg addressOf(IrModule.Obj obj) {//取得对象收地址
        IrModule.Arg result = temp(obj.type);
        //(ADDRESS, a, _, %t0)
        emit(IrModule.Op.ADDRESS, IrModule.Arg.obj(obj), null, result);
        return result;
    }

    //算出元素地址
    private IrModule.Arg index(IrModule.Arg base, IrModule.Arg offset) {
        //result保存地址，type保存该地址指向的元素类型
        IrModule.Arg result = temp(base.type.getElement());
        //(INDEX, %t0, 2, %t1)
        emit(IrModule.Op.INDEX, base, offset, result);
        return result;
    }

    //普通表达式 按表达式种类处理
    //x + 2 生成
    //(LOAD, x,   _, %t0)
    //(ADD,  %t0, 2, %t1)
    private IrModule.Arg expr(BranchNode node) {
        ExprInfo info = sem.getExp(node);
        ValueType type = info == null ? ValueType.INT : info.getType();

        String name = node.getName();
        if (name.equals("Number")) {
            Token token = ((frontend.ast.TokenNode) node.getChildren().get(0)).getToken();
            return IrModule.Arg.imm(((Number) token.getValue()).intValue(), type);
        }
        if (name.equals("PrimaryExp")) {
            return expr(primary(node));
        }
        if (name.equals("LVal")) {
            IrModule.Arg loc = address(node);
            if (type.isArray()) {
                return addressOf(loc.obj); //数组名返回首地址
            }
            return unary(IrModule.Op.LOAD, loc, type);
        }

        if (name.equals("UnaryExp")) { //处理负号，转换，函数调用等等
            return unaryExpr(node, type);
        }

        List<AstNode> children = node.getChildren();
        IrModule.Arg left = expr((BranchNode) children.get(0));
        if (children.size() == 1) { //只有一个孩子直接返回
            return left;
        }

        TokenType op = ((frontend.ast.TokenNode) children.get(1)).getToken().getType();
        IrModule.Arg right = expr((BranchNode) children.get(2));
        return binary(binaryOp(op), left, right, type);
    }

    //找到基本表达式的内容
    private BranchNode primary(BranchNode node) {
        BranchNode exp = node.getChild("Exp");
        if (exp != null) return exp;

        BranchNode lval = node.getChild("LVal");
        if (lval != null) return lval;

        return node.getChild("Number");
    }

    private IrModule.Op binaryOp(TokenType type) {
        if (type == TokenType.PLUS) return IrModule.Op.ADD;
        if (type == TokenType.MINU) return IrModule.Op.SUB;
        if (type == TokenType.MULT) return IrModule.Op.MUL;
        if (type == TokenType.DIV) return IrModule.Op.DIV;
        if (type == TokenType.MOD) return IrModule.Op.MOD;
        if (type == TokenType.LSS) return IrModule.Op.LT;
        if (type == TokenType.LEQ) return IrModule.Op.LE;
        if (type == TokenType.GRE) return IrModule.Op.GT;
        if (type == TokenType.GEQ) return IrModule.Op.GE;
        if (type == TokenType.EQL) return IrModule.Op.EQ;
        return IrModule.Op.NE;
    }

    //处理一元表达式
    //函数调用        → call
    //普通基本表达式  → expr(primary)
    //类型转换        → CAST
    //一元运算        → 正号直接返回、NEG、NOT
    private IrModule.Arg unaryExpr(BranchNode node, ValueType type) {
        if (node.getToken(TokenType.IDENFR) != null) {
            FunctionSymbol symbol = (FunctionSymbol) sem.getSymbol(node);
            return call(node, symbol);//比如f(2)
        }

        BranchNode primary = node.getChild("PrimaryExp");
        if (primary != null) {
            return expr(primary);
        }
        //类型转换 (char) x
        IrModule.Arg value = expr(node.getChild("UnaryExp"));
        BranchNode cast = node.getChild("BType");
        if (cast != null) {
            return unary(IrModule.Op.CAST, value, type);
        }
        BranchNode op = node.getChild("UnaryOp");
        TokenType token = ((frontend.ast.TokenNode) op.getChildren().get(0))
                        .getToken().getType();
        if (token == TokenType.PLUS) {//+x
            return value;
        }
        if (token == TokenType.MINU) {//-x
            return unary(IrModule.Op.NEG, value, type);
        }//!x
        return unary(IrModule.Op.NOT, value, ValueType.INT);
    }

    //函数调用与库函数
    private IrModule.Arg call(BranchNode node, FunctionSymbol symbol) {
        List<IrModule.Arg> args = new ArrayList<>();
        BranchNode params = node.getChild("FuncRParams");
        if (params != null) {
            for (BranchNode exp : params.getNodes("Exp")) {
                args.add(expr(exp));// 先把全部实参计算完 f(x+1,3)
            }
            //LOAD x → %t0
            //CALL _f_add，参数列表为 [%t0, 5]，返回值放 %t1
        }
        current.maxArgs = Math.max(current.maxArgs, args.size());
        ValueType type = symbol.getType();
        IrModule.Arg result = type == ValueType.VOID ? null : temp(type);

        if (symbol.getScope() == 0) {
            int service = service(symbol.getName());
            emitSystem(service, args, result);
        }
        else {
            current.code.add(new IrModule.Ins(IrModule.Op.CALL, IrModule.Arg.label("_f_" + symbol.getName()),
                            null, result, args));
        }
        return result;
    }

    private int service(String name) {
        if (name.equals("get_int")) return 5;
        if (name.equals("get_char")) return 12;
        if (name.equals("get_string")) return 8;
        if (name.equals("put_int")) return 1;
        if (name.equals("put_char")) return 11;
        // put_string 和 put_str
        return 4;
    }

    //声明和初始化,建立IR对象，初始化
    //decl处理一整条声明
    private void decl(BranchNode node) {
        //常量变量分别处理
        BranchNode constDecl = node.getChild("ConstDecl");
        if (constDecl != null) {
            for (BranchNode def : constDecl.getNodes("ConstDef")) {
                define(def, def.getChild("ConstInitVal"), true);
            }
            return;
        }
        BranchNode varDecl = node.getChild("VarDecl");
        for (BranchNode def : varDecl.getNodes("VarDef")) {
            define(def, def.getChild("InitVal"), false);
        }
    }

    //处理其中一个变量或常量的定义
    private void define(BranchNode def, BranchNode init, boolean constant) {
        ObjectSymbol symbol = (ObjectSymbol) sem.getSymbol(def);
        ValueType type = symbol.getType();
        BranchNode sizeNode = def.getChild("ConstExp");
        int count = sizeNode == null ? 1 : constants.eval(sizeNode);//确定元素数量

        //顶层声明或static使用全局存储，其他对象使用局部存储
        boolean global = current == null || symbol.isStatic();
        IrModule.Obj obj = newObject(symbol, count, global);
        List<Integer> fixed = new ArrayList<>();//编译时已经确定的整数值
        //初值的语法树节点，还没有算成数值
        List<BranchNode> expressions = init == null ? List.of() : init.getNodes(constant ? "ConstExp" : "Exp");

        Token string = init == null ? null : init.getToken(TokenType.STRCON);
        if (string != null) {
            String value = (String) string.getValue();
            for (int i = 0; i < count && i < value.length(); i++) {
                fixed.add((int) value.charAt(i));
            }
        }
        else if (global || constant) {
            for (BranchNode expression : expressions) {
                fixed.add(constants.eval(expression));
            }
        }
        if (constant) {
            while (fixed.size() < count) {
                fixed.add(0);//a 的符号 → [7, 0, 0]
            }
            constants.save(symbol, fixed);
        }
        if (global) {
            obj.init.addAll(fixed);
            module.globals.add(obj);
            return;
        }
        if (init == null) { //普通局部对象
            return;
        }
        if (!type.isArray()) {
            emitStore(expr(expressions.get(0)), IrModule.Arg.obj(obj));
            return;
        }

        IrModule.Arg base = addressOf(obj);//先获得首地址
        if (string != null || constant) { //字符串或者常量直接写入fixed
            for (int i = 0; i < fixed.size(); i++) {
                emitStore(IrModule.Arg.imm(fixed.get(i), type.getElement()),
                        index(base, IrModule.Arg.imm(i, ValueType.INT)));
            }
        }
        else {
            for (int i = 0; i < expressions.size(); i++) {
                emitStore(expr(expressions.get(i)),//普通变量数组通过expr生成各个初值计算指令
                        index(base, IrModule.Arg.imm(i, ValueType.INT)));
            }
        }
        int initialized = string != null || constant ? fixed.size() : expressions.size();//数组其余部分补零
        if (initialized < count) {
            emit(IrModule.Op.ZERO, index(base, IrModule.Arg.imm(initialized, ValueType.INT)),
                    IrModule.Arg.imm(count - initialized, ValueType.INT), null);
        }
    }

    //普通语句
    private void block(BranchNode node) {
        for (BranchNode item : node.getNodes("BlockItem")) {
            BranchNode decl = item.getChild("Decl");
            if (decl != null) {
                decl(decl);
            }
            else {
                stmt((StmtNode) item.getChild("Stmt"));
            }
        }
    }

    private void stmt(StmtNode node) {
        StmtKind kind = node.getKind();
        if (kind == StmtKind.BLOCK) {
            block(node.getChild("Block"));
        }
        else if (kind == StmtKind.ASSIGN) {
            emitStore(expr(node.getChild("Exp")), address(node.getChild("LVal")));
        }
        else if (kind == StmtKind.EXPRESSION) {
            BranchNode expression = node.getChild("Exp");
            if (expression != null) {
                expr(expression);
            }
        }
        else if (kind == StmtKind.IF) {
            ifStmt(node);
        }
        else if (kind == StmtKind.WHILE) {
            whileStmt(node);
        }
        else if (kind == StmtKind.SWITCH) {
            switchStmt(node);
        }
        else if (kind == StmtKind.BREAK) {
            jump(breakLabels.peek());
        }
        else if (kind == StmtKind.CONTINUE) {
            jump(continueLabels.peek());
        }
        else if (kind == StmtKind.RETURN) {
            BranchNode value = node.getChild("Exp");
            emit(IrModule.Op.RETURN, value == null ? null : expr(value), null, null);
        }
        else if (kind == StmtKind.PRINTF) {
            printf(node);
        }
    }

    //条件生成与短路逻辑
    //要判断的节点, 真时跳到哪里, 假时跳到哪里
    private void cond(BranchNode node, IrModule.Arg yes, IrModule.Arg no) {
        String name = node.getName();
        if (name.equals("Cond") || name.equals("LOrExp") || name.equals("LAndExp")) {
            List<AstNode> children = node.getChildren();
            if (children.size() == 1) {
                cond((BranchNode) children.get(0), yes, no);
                return;
            }
            IrModule.Arg next = label();
            BranchNode left = (BranchNode) children.get(0);
            BranchNode right = (BranchNode) children.get(2);
            if (name.equals("LAndExp")) {
                cond(left, next, no);//左侧为真才继续计算右侧
            }
            else {
                cond(left, yes, next);// 左侧为真可以直接成功，只有为假才算右侧
            }
            mark(next);
            cond(right, yes, no);
            return;
        }
        IrModule.Arg value = expr(node);
        emit(IrModule.Op.BRANCH, value, yes, null);
        jump(no);
    }

    private void ifStmt(StmtNode node) {
        List<BranchNode> branches = node.getNodes("Stmt");
        IrModule.Arg yes = label();//then开始位置
        IrModule.Arg end = label();//整个if结束位置
        //有else时，no去else，要不然就直接去end
        IrModule.Arg no = branches.size() == 2 ? label() : end;
        cond(node.getChild("Cond"), yes, no);
        mark(yes);//标出then
        stmt((StmtNode) branches.get(0));
        if (branches.size() == 2) {
            jump(end);
            mark(no);
            stmt((StmtNode) branches.get(1));
        }
        mark(end);
    }

    private void whileStmt(StmtNode node) {
        IrModule.Arg test = label();// 判断条件的位置
        IrModule.Arg body = label();// 循环体开始的位置
        IrModule.Arg end = label();// 循环结束的位置
        mark(test);
        cond(node.getChild("Cond"), body, end);
        mark(body);
        breakLabels.push(end);//用栈，嵌套循环找到最近一层
        continueLabels.push(test);
        stmt((StmtNode) node.getChild("Stmt"));
        continueLabels.pop();
        breakLabels.pop();
        jump(test);
        mark(end);
    }

    private void switchStmt(StmtNode node) {
        // 只计算一次选择表达式
        IrModule.Arg value = expr(node.getChild("Exp"));

        IrModule.Arg end = label();
        IrModule.Arg defaultLabel = end;
        List<BranchNode> cases = node.getNodes("CaseStmt");//所有 case/default 节点
        List<IrModule.Arg> labels = new ArrayList<>();
        for (BranchNode item : cases) {
            IrModule.Arg target = label();
            labels.add(target);

            BranchNode number = item.getChild("Number");
            if (number == null) {
                defaultLabel = target;
                continue;
            }
            //普通case
            IrModule.Arg caseValue = IrModule.Arg.imm(
                    constants.eval(number), sem.getExp(node.getChild("Exp")).getType());
            IrModule.Arg equal = binary(IrModule.Op.EQ, value, caseValue, ValueType.INT);
            emit(IrModule.Op.BRANCH, equal, target, null);
        }
        jump(defaultLabel);
        breakLabels.push(end);
        for (int i = 0; i < cases.size(); i++) {
            mark(labels.get(i));
            for (BranchNode statement : cases.get(i).getNodes("Stmt")) {
                stmt((StmtNode) statement);
            }
        }
        breakLabels.pop();
        mark(end);
    }

    private void printf(StmtNode node) {
        String format = (String) node.getToken(TokenType.STRCON).getValue();
        List<IrModule.Arg> args = new ArrayList<>();
        for (BranchNode exp : node.getNodes("Exp")) {
            args.add(expr(exp));
        }
        StringBuilder text = new StringBuilder();
        int index = 0;
        for (int i = 0; i < format.length(); i++) {
            char ch = format.charAt(i);
            if (ch != '%' || i + 1 >= format.length()) {
                text.append(ch);
                continue;
            }
            char kind = format.charAt(++i);
            if (kind != 'd' && kind != 'c' && kind != 's') {
                text.append('%').append(kind);
                continue;
            }
            emitText(text);
            int service = kind == 'd' ? 1 : kind == 'c' ? 11 : 4;
            emitSystem(service, List.of(args.get(index++)), null);
        }
        emitText(text);
    }

    private void emitText(StringBuilder text) {
        if (text.length() == 0) {
            return;
        }
        String name = "_str_" + stringId++;
        module.strings.add(new IrModule.Str(name, text.toString()));
        emitSystem(4, List.of(IrModule.Arg.label(name)), null);
        text.setLength(0);
    }

    public IrModule generate(CompUnitNode root) {
        for (BranchNode decl : root.getNodes("Decl")) {
            decl(decl);
        }

        for (BranchNode func : root.getNodes("FuncDef")) {
            function(func);
        }

        function(root.getChild("MainFuncDef"));
        return module;
    }

    private void function(BranchNode node) {
        boolean main = node.getName().equals("MainFuncDef");
        String name = main ? "main" : "_f_" + node.getToken(TokenType.IDENFR).getOrigin();

        ValueType type = main ? ValueType.INT : functionType(node.getChild("FuncType"));

        IrModule.Fun old = current;
        current = new IrModule.Fun(name, type);
        module.funcs.add(current);
        tempId = 0;
        BranchNode params = node.getChild("FuncFParams");

        if (params != null) {
            for (BranchNode param : params.getNodes("FuncFParam")) {
                ObjectSymbol symbol = (ObjectSymbol) sem.getSymbol(param);

                IrModule.Obj obj = createLocal(symbol, 1);
                // createLocal 已经加入 locals。
                // 此处只再加入 params，不重复加入 locals。
                current.params.add(obj);
            }
        }
        block(node.getChild("Block"));
        if (type == ValueType.VOID) {
            emit(IrModule.Op.RETURN, null, null, null);
        }
        current.tempCount = tempId;
        current = old;
    }

    private ValueType functionType(BranchNode node) {
        if (node.getToken(TokenType.CHARTK) != null) {
            return ValueType.CHAR;
        }
        if (node.getToken(TokenType.VOIDTK) != null) {
            return ValueType.VOID;
        }
        return ValueType.INT;
    }
}
