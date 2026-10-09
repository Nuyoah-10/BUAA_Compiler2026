package frontend.lexer;
import java.util.Map;
public enum TokenType {
    IDENFR,
    INTCON,
    CHARCON,
    STRCON,

    CONTINUETK,
    DEFAULTTK,
    PRINTFTK,
    RETURNTK,
    STATICTK,
    BREAKTK,
    CONSTTK,
    WHILETK,
    CASETK,
    CHARTK,
    ELSETK,
    MAINTK,
    VOIDTK,
    INTTK,
    IFTK,
    SWITCHTK,

    NEQ,
    LEQ,
    EQL,
    GEQ,
    OR,
    NOT,
    MOD,
    LPARENT,
    RPARENT,
    MULT,
    PLUS,
    COMMA,
    DIV,
    COLON,
    SEMICN,
    LSS,
    ASSIGN,
    GRE,
    LBRACK,
    RBRACK,
    LBRACE,
    RBRACE,
    MINU,
    AND,

    EOF;

    private static final Map<String, TokenType> KEYWORDS =
            Map.ofEntries(
                    Map.entry("break", BREAKTK),
                    Map.entry("case", CASETK),
                    Map.entry("char", CHARTK),
                    Map.entry("const", CONSTTK),
                    Map.entry("continue", CONTINUETK),
                    Map.entry("default", DEFAULTTK),
                    Map.entry("else", ELSETK),
                    Map.entry("if", IFTK),
                    Map.entry("int", INTTK),
                    Map.entry("main", MAINTK),
                    Map.entry("printf", PRINTFTK),
                    Map.entry("return", RETURNTK),
                    Map.entry("static", STATICTK),
                    Map.entry("switch", SWITCHTK),
                    Map.entry("void", VOIDTK),
                    Map.entry("while", WHILETK)
            );

    public static TokenType getTokenType(String token) {
        return KEYWORDS.getOrDefault(token, IDENFR);
    }
}
