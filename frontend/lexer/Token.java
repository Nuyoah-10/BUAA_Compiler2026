package frontend.lexer;
public class Token {
    private final TokenType type;
    private final String origin;
    private final Object value;
    private final int line;

    public Token(TokenType type, String lexeme, Object value, int line) {
        this.type = type;
        this.origin = lexeme;
        this.value = value;
        this.line = line;
    }

    public TokenType getType() {
        return type;
    }

    public String getOrigin() {
        return origin;
    }

    public Object getValue() {
        return value;
    }

    public int getLine() {
        return line;
    }

    public boolean is(TokenType exType) {
        return type == exType;
    }

    public String toLexer() {
        return type.name() + " " + origin;
    }
}
