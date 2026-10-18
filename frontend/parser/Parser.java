package frontend.parser;

import error.ErrorRecorder;
import frontend.ast.TokenNode;
import frontend.ast.nodes.AddExpNode;
import frontend.ast.nodes.BTypeNode;
import frontend.ast.nodes.BlockItemNode;
import frontend.ast.nodes.BlockNode;
import frontend.ast.nodes.CaseStmtNode;
import frontend.ast.nodes.CompUnitNode;
import frontend.ast.nodes.CondNode;
import frontend.ast.nodes.ConstDeclNode;
import frontend.ast.nodes.ConstDefNode;
import frontend.ast.nodes.ConstExpNode;
import frontend.ast.nodes.ConstInitValNode;
import frontend.ast.nodes.DeclNode;
import frontend.ast.nodes.ExpNode;
import frontend.ast.nodes.FuncDefNode;
import frontend.ast.nodes.FuncFParamNode;
import frontend.ast.nodes.FuncFParamsNode;
import frontend.ast.nodes.FuncRParamsNode;
import frontend.ast.nodes.FuncTypeNode;
import frontend.ast.nodes.InitValNode;
import frontend.ast.nodes.LAndExpNode;
import frontend.ast.nodes.LOrExpNode;
import frontend.ast.nodes.LValNode;
import frontend.ast.nodes.MainFuncDefNode;
import frontend.ast.nodes.MulExpNode;
import frontend.ast.nodes.NumberNode;
import frontend.ast.nodes.PrimaryExpNode;
import frontend.ast.nodes.RelExpNode;
import frontend.ast.nodes.StmtKind;
import frontend.ast.nodes.StmtNode;
import frontend.ast.nodes.UnaryExpNode;
import frontend.ast.nodes.UnaryOpNode;
import frontend.ast.nodes.VarDeclNode;
import frontend.ast.nodes.VarDefNode;
import frontend.ast.nodes.EqExpNode;
import frontend.lexer.Token;
import frontend.lexer.TokenType;

import java.util.List;

public class Parser {
    private final TokenStream stream;
    private final ErrorRecorder errorRecorder;

    public Parser(List<Token> tokens, ErrorRecorder errorRecorder) {
        this.stream = new TokenStream(tokens);
        this.errorRecorder = errorRecorder;
    }

    private boolean is(TokenType type) {
        return stream.is(type);
    }

    public TokenNode take() {
        return new TokenNode(stream.consume());
    }

    private TokenNode expect(TokenType expected) {//错误直接抛异常
        if (is(expected)) {
            return take();
        }
        Token actual = stream.current();
        throw new IllegalStateException(String.format("Expected %s but got %s", expected, actual));
    }

    //三种输出错误判断记录
    private TokenNode expectSemicolon() {//分号
        if (is (TokenType.SEMICN)) {
            return take();
        }
        errorRecorder.report(stream.previousLine(), 'i');
        return null;
    }

    private TokenNode expectRightParenthesis() {//右小括号
        if (is(TokenType.RPARENT)) {
            return take();
        }
        errorRecorder.report(stream.previousLine(), 'j');
        return null;
    }

    private TokenNode expectRightBracket() {//右中括号
        if (is(TokenType.RBRACK)) {
            return take();
        }
        errorRecorder.report(stream.previousLine(), 'k');
        return null;
    }

    //正式编译
    public CompUnitNode parseCompUnit() {
        CompUnitNode node = new CompUnitNode();
        while (isTopDeclStart()) {
            node.addChild(parseDecl());
        }
        while (isFuncDefStart()) {
            node.addChild(parseFuncDef());
        }
        node.addChild(parseMainFuncDef());
        return node;
    }

    //判断是否是全局变量的开始
    private boolean isTopDeclStart() {
        if (is (TokenType.CONSTTK) || is(TokenType.STATICTK)) {
            return true;//const static
        }
        if (!is(TokenType.INTTK) && !is(TokenType.CHARTK)) {
            return false;
        }
        if (is(TokenType.INTTK) && stream.is(1,TokenType.MAINTK)) {
            return false;
        }
        return !(stream.is(1,TokenType.IDENFR) && stream.is(2,TokenType.LPARENT));
    }

    private boolean isFuncDefStart() {
        if (is(TokenType.VOIDTK)) {
            return true;
        }
        return (is(TokenType.INTTK) || is(TokenType.CHARTK)) && stream.is(1,TokenType.IDENFR) && stream.is(2,TokenType.LPARENT);
    }

    private DeclNode parseDecl() {
        DeclNode node = new DeclNode();
        if (is(TokenType.CONSTTK)) {
            node.addChild(parseConstDecl());
        }
        else {
            node.addChild(parseVarDecl());
        }
        return node;
    }

    private ConstDeclNode parseConstDecl() {
        ConstDeclNode node = new ConstDeclNode();
        node.addChild(expect(TokenType.CONSTTK));
        node.addChild(parseBType());
        node.addChild(parseConstDef());

        while (is(TokenType.COMMA)) { //逗号
            node.addChild(take());
            node.addChild(parseConstDef());
        }
        node.addChild(expectSemicolon());
        return node;
    }

    private BTypeNode parseBType() {
        BTypeNode node = new BTypeNode();
        if (is(TokenType.INTTK) ||  is(TokenType.CHARTK)) {
            node.addChild(take());
        }
        else {
            expect(TokenType.INTTK);
        }
        return node;
    }

    //Ident [ '[' ConstExp ']' ] '=' ConstInitVal
    private ConstDefNode parseConstDef() {
        ConstDefNode node = new ConstDefNode();
        node.addChild(expect(TokenType.IDENFR));
        if (is(TokenType.LBRACK)) {
            node.addChild(take());
            node.addChild(parseConstExp());
            node.addChild(expectRightBracket());
        }
        node.addChild(expect(TokenType.ASSIGN));
        node.addChild(parseConstInitVal());
        return node;
    }

    //ConstExp | '{' [ConstExp {',' ConstExp}] '}' | StringConst
    private ConstInitValNode parseConstInitVal() {
        ConstInitValNode node = new ConstInitValNode();
        if (is(TokenType.STRCON)) {
            node.addChild(take());
            return node;
        }
        if (!is(TokenType.LBRACE)) {
            node.addChild(parseConstExp());
            return node;
        }
        node.addChild(take());
        if (!is(TokenType.RBRACE)) {
            node.addChild(parseConstExp());
            while (is(TokenType.COMMA)) {
                node.addChild(take());
                node.addChild(parseConstExp());
            }
        }
        node.addChild(expect(TokenType.RBRACE));
        return node;
    }

    //['static'] BType VarDef {',' VarDef} ';'
    private VarDeclNode parseVarDecl() {
        VarDeclNode node = new VarDeclNode();
        if (is(TokenType.STATICTK)) {
            node.addChild(take());
        }
        node.addChild(parseBType());
        node.addChild(parseVarDef());
        while (is(TokenType.COMMA)) {
            node.addChild(take());
            node.addChild(parseVarDef());
        }
        node.addChild(expectSemicolon());
        return node;
    }

    //Ident ['[' ConstExp ']' | Ident ['[' ConstExp ']'] '=' InitVal
    private VarDefNode parseVarDef() {
        VarDefNode node = new VarDefNode();
        node.addChild(expect(TokenType.IDENFR));
        if (is(TokenType.LBRACK)) {
            node.addChild(take());
            node.addChild(parseConstExp());
            node.addChild(expectRightBracket());
        }
        if (is(TokenType.ASSIGN)) {
            node.addChild(take());
            node.addChild(parseInitVal());
        }
        return node;
    }

    //Exp | '{' [Exp {',' Exp}] '}' | StringConst
    private InitValNode parseInitVal() {
        InitValNode node = new InitValNode();
        if (is(TokenType.STRCON)) {
            node.addChild(take());
            return node;
        }
        if (!is(TokenType.LBRACE)) {
            node.addChild(parseExp());
            return node;
        }
        node.addChild(take());
        if (!is(TokenType.RBRACE)) {
            node.addChild(parseExp());
            while (is(TokenType.COMMA)) {
                node.addChild(take());
                node.addChild(parseExp());
            }
        }
        node.addChild(expect(TokenType.RBRACE));
        return node;
    }

    //函数
    // FuncType Ident '(' [FuncFParams] ')' Block
    private FuncDefNode parseFuncDef() {
        FuncDefNode node = new FuncDefNode();
        node.addChild(parseFuncType());
        node.addChild(expect(TokenType.IDENFR));
        node.addChild(expect(TokenType.LPARENT));
        if (isBTypeStart()) {
            node.addChild(parseFuncFParams());
        }
        node.addChild(expectRightParenthesis());
        node.addChild(parseBlock());
        return node;
    }

    //MainFuncDef → 'int' 'main' '(' ')' Block
    private MainFuncDefNode parseMainFuncDef() {
        MainFuncDefNode node = new MainFuncDefNode();
        node.addChild(expect(TokenType.INTTK));
        node.addChild(expect(TokenType.MAINTK));
        node.addChild(expect(TokenType.LPARENT));
        node.addChild(expectRightParenthesis());
        node.addChild(parseBlock());
        return node;
    }

    //FuncType → 'void' | 'int' | 'char'
    private FuncTypeNode parseFuncType() {
        FuncTypeNode node = new FuncTypeNode();
        if (is(TokenType.VOIDTK) || is(TokenType.INTTK) || is(TokenType.CHARTK)) {
            node.addChild(take());
        }
        else {
            expect(TokenType.VOIDTK);
        }
        return node;
    }

    //FuncFParams → FuncFParam {',' FuncFParam}
    private FuncFParamsNode parseFuncFParams() {
        FuncFParamsNode node = new FuncFParamsNode();
        node.addChild(parseFuncFParam());
        while (is(TokenType.COMMA)) {
            node.addChild(take());
            node.addChild(parseFuncFParam());
        }
        return node;
    }

    //FuncFParam → BType Ident ['[' ']']
    private FuncFParamNode parseFuncFParam() {
        FuncFParamNode node = new FuncFParamNode();
        node.addChild(parseBType());
        node.addChild(expect(TokenType.IDENFR));
        if (is(TokenType.LBRACK)) {
            node.addChild(take());
            node.addChild(expectRightBracket());
        }
        return node;
    }

    private boolean isBTypeStart() {
        return is(TokenType.INTTK) || is(TokenType.CHARTK);
    }

    //语句
    //Block → '{' {BlockItem} '}'
    private BlockNode parseBlock() {
        BlockNode node = new BlockNode();
        node.addChild(expect(TokenType.LBRACE));
        while (!is(TokenType.RBRACE) && !stream.isAtEnd()) {
            node.addChild(parseBlockItem());
        }
        node.addChild(expect(TokenType.RBRACE));
        return node;
    }

    //BlockItem → Decl | Stmt
    private BlockItemNode parseBlockItem() {
        BlockItemNode node = new BlockItemNode();
        if (isBlockDeclStart()) {
            node.addChild(parseDecl());
        }
        else {
            node.addChild(parseStmt());
        }
        return node;
    }

    private boolean isBlockDeclStart() {
        return is(TokenType.CONSTTK) || is(TokenType.STATICTK) || is(TokenType.INTTK) || is(TokenType.CHARTK);
    }

    private StmtNode parseStmt() {
        if (is(TokenType.LBRACE)) {
            return parseBlockStmt();
        }
        if (is(TokenType.IFTK)) {
            return parseIfStmt();
        }
        if (is(TokenType.WHILETK)) {
            return parseWhileStmt();
        }

        if (is(TokenType.SWITCHTK)) {
            return parseSwitchStmt();
        }
        if (is(TokenType.BREAKTK)) {
            return parseBreakStmt();
        }
        if (is(TokenType.CONTINUETK)) {
            return parseContinueStmt();
        }
        if (is(TokenType.RETURNTK)) {
            return parseReturnStmt();
        }
        if (is(TokenType.PRINTFTK)) {
            return parsePrintfStmt();
        }
        return parseAssignmentOrExpressionStmt();
    }

    private StmtNode parseBlockStmt() {
        StmtNode node = new StmtNode(StmtKind.BLOCK);
        node.addChild(parseBlock());
        return node;
    }

    //'if' '(' Cond ')' Stmt ['else' Stmt]
    private StmtNode parseIfStmt() {
        StmtNode node = new StmtNode(StmtKind.IF);
        node.addChild(expect(TokenType.IFTK));
        node.addChild(expect(TokenType.LPARENT));
        node.addChild(parseCond());
        node.addChild(expectRightParenthesis());
        node.addChild(parseStmt());
        if (is(TokenType.ELSETK)) {
            node.addChild(take());
            node.addChild(parseStmt());
        }
        return node;
    }

    //Stmt → 'while' '(' Cond ')' Stmt
    private StmtNode parseWhileStmt() {
        StmtNode node = new StmtNode(StmtKind.WHILE);
        node.addChild(expect(TokenType.WHILETK));
        node.addChild(expect(TokenType.LPARENT));
        node.addChild(parseCond());
        node.addChild(expectRightParenthesis());
        node.addChild(parseStmt());
        return node;
    }

    //'switch' '(' Exp ')' '{' {CaseStmt} '}'
    private StmtNode parseSwitchStmt() {
        StmtNode node = new StmtNode(StmtKind.SWITCH);
        node.addChild(expect(TokenType.SWITCHTK));
        node.addChild(expect(TokenType.LPARENT));
        node.addChild(parseExp());
        node.addChild(expectRightParenthesis());
        node.addChild(expect(TokenType.LBRACE));
        while (is(TokenType.CASETK)
                || is(TokenType.DEFAULTTK)) {
            node.addChild(parseCaseStmt());
        }
        node.addChild(expect(TokenType.RBRACE));
        return node;
    }

    //Stmt → 'break' ';'
    private StmtNode parseBreakStmt() {
        StmtNode node = new StmtNode(StmtKind.BREAK);
        node.addChild(expect(TokenType.BREAKTK));
        node.addChild(expectSemicolon());
        return node;
    }

    //Stmt → 'continue' ';'
    private StmtNode parseContinueStmt() {
        StmtNode node = new StmtNode(StmtKind.CONTINUE);
        node.addChild(expect(TokenType.CONTINUETK));
        node.addChild(expectSemicolon());
        return node;
    }

    //Stmt → 'return' [Exp] ';'
    private StmtNode parseReturnStmt() {
        StmtNode node = new StmtNode(StmtKind.RETURN);
        node.addChild(expect(TokenType.RETURNTK));
        if (isExpressionStart()) {
            node.addChild(parseExp());
        }
        node.addChild(expectSemicolon());
        return node;
    }

    //'printf' '(' StringConst {',' Exp} ')' ';'
    private StmtNode parsePrintfStmt() {
        StmtNode node = new StmtNode(StmtKind.PRINTF);
        node.addChild(expect(TokenType.PRINTFTK));
        node.addChild(expect(TokenType.LPARENT));
        node.addChild(expect(TokenType.STRCON));
        while (is(TokenType.COMMA)) {
            node.addChild(take());
            node.addChild(parseExp());
        }
        node.addChild(expectRightParenthesis());
        node.addChild(expectSemicolon());
        return node;
    }

    //Stmt → LVal '=' Exp ';' | [Exp] ';'
    private StmtNode parseAssignmentOrExpressionStmt() {
        if (isAssignmentStart()) {
            StmtNode node = new StmtNode(StmtKind.ASSIGN);
            node.addChild(parseLVal());
            node.addChild(expect(TokenType.ASSIGN));
            node.addChild(parseExp());
            node.addChild(expectSemicolon());
            return node;
        }
        if (is(TokenType.SEMICN)) {
            StmtNode node = new StmtNode(StmtKind.EMPTY);
            node.addChild(take());
            return node;
        }
        StmtNode node = new StmtNode(StmtKind.EXPRESSION);
        node.addChild(parseExp());
        node.addChild(expectSemicolon());
        return node;
    }

    //判断LVal '=' Exp ';'
    private boolean isAssignmentStart() {
        if (!is(TokenType.IDENFR)) {
            return false;
        }
        if (stream.is(1, TokenType.ASSIGN)) {
            return true;
        }
        if (!stream.is(1, TokenType.LBRACK)) {
            return false;
        }
        int offset = 2;
        int bracketDepth = 1;
        while (true) {
            TokenType type = stream.peek(offset).getType();
            if (type == TokenType.EOF || type == TokenType.SEMICN || type == TokenType.RBRACE) {
                return false;
            }
            if (type == TokenType.ASSIGN) {
                return true;
            }
            if (type == TokenType.LBRACK) {
                bracketDepth++;
            }
            else if (type == TokenType.RBRACK) {
                bracketDepth--;
                if (bracketDepth == 0) {
                    return stream.is(offset + 1, TokenType.ASSIGN);
                }
            }
            offset++;
        }
    }

    //'case' Number ':' {Stmt} | 'default' ':' {Stmt}
    private CaseStmtNode parseCaseStmt() {
        CaseStmtNode node = new CaseStmtNode();
        if (is(TokenType.CASETK)) {
            node.addChild(take());
            node.addChild(parseNumber());
            node.addChild(expect(TokenType.COLON));
        }
        else {
            node.addChild(expect(TokenType.DEFAULTTK));
            node.addChild(expect(TokenType.COLON));
        }
        while (!is(TokenType.CASETK) && !is(TokenType.DEFAULTTK) && !is(TokenType.RBRACE) && !stream.isAtEnd()) {
            node.addChild(parseStmt());
        }
        return node;
    }

    //Exp → AddExp
    private ExpNode parseExp() {
        ExpNode node = new ExpNode();
        node.addChild(parseAddExp());
        return node;
    }

    //Cond → LOrExp
    private CondNode parseCond() {
        CondNode node = new CondNode();
        node.addChild(parseLOrExp());
        return node;
    }

    //LVal → Ident ['[' Exp ']']
    private LValNode parseLVal() {
        LValNode node = new LValNode();
        node.addChild(expect(TokenType.IDENFR));
        if (is(TokenType.LBRACK)) {
            node.addChild(take());
            node.addChild(parseExp());
            node.addChild(expectRightBracket());
        }
        return node;
    }
    //PrimaryExp → '(' Exp ')' | LVal | Number
    private PrimaryExpNode parsePrimaryExp() {
        PrimaryExpNode node = new PrimaryExpNode();
        if (is(TokenType.LPARENT)) {
            node.addChild(take());
            node.addChild(parseExp());
            node.addChild(expectRightParenthesis());
        }
        else if (is(TokenType.IDENFR)) {
            node.addChild(parseLVal());
        }
        else {
            node.addChild(parseNumber());
        }
        return node;
    }

    //Number → IntConst | CharConst
    private NumberNode parseNumber() {
        NumberNode node = new NumberNode();
        if (is(TokenType.INTCON) || is(TokenType.CHARCON)) {
            node.addChild(take());
        }
        else {
            expect(TokenType.INTCON);
        }
        return node;
    }

    //UnaryExp → PrimaryExp | Ident '(' [FuncRParams] ')' | UnaryOp UnaryExp | '(' BType ')' UnaryExp
    private UnaryExpNode parseUnaryExp() {
        UnaryExpNode node = new UnaryExpNode();
        if (is(TokenType.IDENFR) && stream.is(1, TokenType.LPARENT)) {
            node.addChild(take());
            node.addChild(take());
            if (isExpressionStart()) {
                node.addChild(parseFuncRParams());
            }
            node.addChild(expectRightParenthesis());
            return node;
        }
        if (isUnaryOperator()) {
            node.addChild(parseUnaryOp());
            node.addChild(parseUnaryExp());
            return node;
        }
        if (isCastStart()) {
            node.addChild(take());
            node.addChild(parseBType());
            node.addChild(expectRightParenthesis());
            node.addChild(parseUnaryExp());
            return node;
        }
        node.addChild(parsePrimaryExp());
        return node;
    }

    private boolean isCastStart() {
        return is(TokenType.LPARENT) && (stream.is(1, TokenType.INTTK) || stream.is(1, TokenType.CHARTK));
    }

    //UnaryOp → '+' | '-' | '!'
    private UnaryOpNode parseUnaryOp() {
        UnaryOpNode node = new UnaryOpNode();
        if (isUnaryOperator()) {
            node.addChild(take());
        }
        return node;
    }

    private boolean isUnaryOperator() {
        return is(TokenType.PLUS) || is(TokenType.MINU) || is(TokenType.NOT);
    }

    //FuncRParams → Exp {',' Exp}
    private FuncRParamsNode parseFuncRParams() {
        FuncRParamsNode node = new FuncRParamsNode();
        node.addChild(parseExp());
        while (is(TokenType.COMMA)) {
            node.addChild(take());
            node.addChild(parseExp());
        }
        return node;
    }

    //MulExp → UnaryExp | MulExp ('*' | '/' | '%') UnaryExp
    private MulExpNode parseMulExp() {
        MulExpNode left = new MulExpNode();
        left.addChild(parseUnaryExp());
        while (is(TokenType.MULT) || is(TokenType.DIV) || is(TokenType.MOD)) {
            MulExpNode parent = new MulExpNode();
            parent.addChild(left);
            parent.addChild(take());
            parent.addChild(parseUnaryExp());
            left = parent;
        }
        return left;
    }

    // AddExp → MulExp | AddExp ('+' | '-') MulExp
    private AddExpNode parseAddExp() {
        AddExpNode left = new AddExpNode();
        left.addChild(parseMulExp());
        while (is(TokenType.PLUS) || is(TokenType.MINU)) {
            AddExpNode parent = new AddExpNode();
            parent.addChild(left);
            parent.addChild(take());
            parent.addChild(parseMulExp());
            left = parent;
        }
        return left;
    }

    //RelExp → AddExp | RelExp ('<' | '>' | '<=' | '>=') AddExp
    private RelExpNode parseRelExp() {
        RelExpNode left = new RelExpNode();
        left.addChild(parseAddExp());
        while (is(TokenType.LSS) || is(TokenType.GRE) || is(TokenType.LEQ) || is(TokenType.GEQ)) {
            RelExpNode parent = new RelExpNode();
            parent.addChild(left);
            parent.addChild(take());
            parent.addChild(parseAddExp());
            left = parent;
        }
        return left;
    }

    // EqExp → RelExp | EqExp ('==' | '!=') RelExp
    private EqExpNode parseEqExp() {
        EqExpNode left = new EqExpNode();
        left.addChild(parseRelExp());
        while (is(TokenType.EQL) || is(TokenType.NEQ)) {
            EqExpNode parent = new EqExpNode();
            parent.addChild(left);
            parent.addChild(take());
            parent.addChild(parseRelExp());
            left = parent;
        }
        return left;
    }

    //LAndExp → EqExp | LAndExp '&&' EqExp
    private LAndExpNode parseLAndExp() {
        LAndExpNode left = new LAndExpNode();
        left.addChild(parseEqExp());
        while (is(TokenType.AND)) {
            LAndExpNode parent = new LAndExpNode();
            parent.addChild(left);
            parent.addChild(take());
            parent.addChild(parseEqExp());
            left = parent;
        }
        return left;
    }

    // LOrExp → LAndExp | LOrExp '||' LAndExp
    private LOrExpNode parseLOrExp() {
        LOrExpNode left = new LOrExpNode();
        left.addChild(parseLAndExp());
        while (is(TokenType.OR)) {
            LOrExpNode parent = new LOrExpNode();
            parent.addChild(left);
            parent.addChild(take());
            parent.addChild(parseLAndExp());
            left = parent;
        }
        return left;
    }

    //ConstExp → AddExp
    private ConstExpNode parseConstExp() {
        ConstExpNode node = new ConstExpNode();
        node.addChild(parseAddExp());
        return node;
    }

    private boolean isExpressionStart() {
        return is(TokenType.IDENFR) || is(TokenType.INTCON) || is(TokenType.CHARCON) || is(TokenType.LPARENT) || is(TokenType.PLUS) || is(TokenType.MINU) || is(TokenType.NOT);
    }
}
