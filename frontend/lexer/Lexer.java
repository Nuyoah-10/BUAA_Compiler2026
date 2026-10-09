package frontend.lexer;

import error.ErrorRecorder;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

public class Lexer {
    private final String input;
    private final ErrorRecorder errorRecorder;
    private final List<Token> tokens;
    private int nowIndex;
    private int nowLine;

    public Lexer(String input,ErrorRecorder errorRecorder) {
        this.input = input;
        this.errorRecorder = errorRecorder;
        this.tokens = new ArrayList<>();
        this.nowIndex = 0;
        this.nowLine = 1;
    }

    public boolean isEnd() {
        return nowIndex >= input.length();
    }

    public char getNowChar() {
        return input.charAt(nowIndex);
    }

    private char lookNextchar() {//不移动
        if (nowIndex + 1 >= input.length()) {
            return '\0';
        }
        return input.charAt(nowIndex + 1);
    }

    private char advance() {
        char ch = input.charAt(nowIndex);
        nowIndex++;
        if (ch == '\n') {
            nowLine++;
        }
        return ch;
    }

    private boolean isIdentifierStart(char ch) {
        return ch == '_' || (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z');
    }

    private boolean isIdentifierPart(char ch) {
        return isIdentifierStart(ch) || isDigit(ch);
    }

    private void scanIdentifier() {
        int start = nowIndex;
        int startLine = nowLine;
        while (!isEnd() && isIdentifierPart(getNowChar())) {
            advance();
        }
        String word = input.substring(start, nowIndex);
        TokenType type = TokenType.getTokenType(word);
        Object value = (type == TokenType.IDENFR) ? word : null;

        tokens.add(new Token(type, word, value, startLine));
    }

    private void scanInteger() {
        int start = nowIndex;
        int startLine = nowLine;
        while (!isEnd() && isDigit(getNowChar())) {
            advance();
        }
        String interger = input.substring(start, nowIndex);
        BigInteger value = new BigInteger(interger);
        tokens.add(new Token(TokenType.INTCON, interger, value, startLine));
    }

    private void scanCharacter() {
        int start = nowIndex;
        int startLine = nowLine;
        advance();
        int value = 0;
        if (!isEnd()) {
            if (getNowChar() == '\\') {
                advance();
                if (!isEnd()) {
                    value = decodeEscape(advance());
                }
            }
            else  {
                value = advance();
            }
        }
        if (!isEnd() && getNowChar() == '\'') {
            advance();
        }
        String character = input.substring(start, nowIndex);
        tokens.add(new Token(TokenType.CHARCON, character, value, startLine));
    }

    private int decodeEscape(char ch) {
        return switch (ch) {
            case 'n' -> '\n';
            case 'r' -> '\r';
            case 't' -> '\t';
            case '0' -> '\0';
            case '\\' -> '\\';
            case '\'' -> '\'';
            default -> ch;
        };
    }

    private void scanString() {
        int start = nowIndex;
        int startLine = nowLine;
        StringBuilder value = new StringBuilder();
        advance();//"
        while (!isEnd() && getNowChar() != '"') {
            if (getNowChar() == '\\' && lookNextchar() == 'n') {
                advance();
                advance();
                value.append('\n');
            }
            else {
                value.append(advance());
            }
        }
        if (!isEnd() && getNowChar() == '"') {
            advance();
        }
        String string = input.substring(start, nowIndex);
        tokens.add(new Token(TokenType.STRCON, string, value.toString(), startLine));
    }

    private void addToken(TokenType type, int start, int startLine) {
        String origin = input.substring(start, nowIndex);
        tokens.add(new Token(type, origin, null, startLine));
    }

    //运算符，分隔符，注释
    private void scanSymbol() {
        int start = nowIndex;
        int startLine = nowLine;
        char ch = advance();

        switch (ch) {
            case '+' -> addToken(TokenType.PLUS, start, startLine);
            case '-' -> addToken(TokenType.MINU, start, startLine);
            case '*' -> addToken(TokenType.MULT, start, startLine);
            case '%' -> addToken(TokenType.MOD, start, startLine);

            case '(' -> addToken(TokenType.LPARENT, start, startLine);
            case ')' -> addToken(TokenType.RPARENT, start, startLine);
            case '[' -> addToken(TokenType.LBRACK, start, startLine);
            case ']' -> addToken(TokenType.RBRACK, start, startLine);
            case '{' -> addToken(TokenType.LBRACE, start, startLine);
            case '}' -> addToken(TokenType.RBRACE, start, startLine);
            case ',' -> addToken(TokenType.COMMA, start, startLine);
            case ';' -> addToken(TokenType.SEMICN, start, startLine);
            case ':' -> addToken(TokenType.COLON, start, startLine);
            case '<' -> addToken(match('=') ? TokenType.LEQ : TokenType.LSS, start, startLine);
            case '>' -> addToken(match('=') ? TokenType.GEQ : TokenType.GRE, start, startLine);
            case '=' -> addToken(match('=') ? TokenType.EQL : TokenType.ASSIGN, start, startLine);
            case '!' -> addToken(match('=') ? TokenType.NEQ : TokenType.NOT, start, startLine);
            case '&' -> {
                if (!match('&')) {
                    errorRecorder.report(startLine, 'a');
                }
                addToken(TokenType.AND, start, startLine);
            }
            case '|' -> {
                if (!match('|')) {
                    errorRecorder.report(startLine, 'a');
                }
                addToken(TokenType.OR, start, startLine);
            }
            case '/' -> {
                if (!isEnd() && getNowChar() == '/') {
                    skipLineComment();
                }
                else if (!isEnd() && getNowChar() == '*') {
                    skipBlockComment();
                }
                else {
                    addToken(TokenType.DIV, start, startLine);
                }
            }
            default -> {}
        }
    }

    private boolean match(char expected) {
        if (isEnd() || getNowChar() != expected) {
            return false;
        }
        advance();
        return true;
    }

    //跳过 // 单行注释。
    private void skipLineComment() {
        advance();
        while (!isEnd() && getNowChar() != '\n') {
            advance();
        }
    }

    //跳过块注释。
    private void skipBlockComment() {
        advance(); //*
        while (!isEnd()) {
            if (getNowChar() == '*' && lookNextchar() == '/') {
                advance();
                advance();
                return;
            }
            advance();
        }
    }

    private boolean isDigit(char ch) {
        return ch >= '0' && ch <= '9';
    }

    private boolean isWhitespace(char ch) {
        return ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n';
    }

    private void scanNextToken() {
        char ch = getNowChar();
        if (isWhitespace(ch)) {
            advance();
        }
        else if (isIdentifierStart(ch)) {
            scanIdentifier();
        }
        else if (isDigit(ch)) {
            scanInteger();
        }
        else if (ch == '\'') {
            scanCharacter();
        }
        else if (ch == '"') {
            scanString();
        }
        else {
            scanSymbol();
        }
    }

    public List<Token> getTokens() {
        while (!isEnd()) {
            scanNextToken();
        }
        return new ArrayList<>(tokens);
    }
}