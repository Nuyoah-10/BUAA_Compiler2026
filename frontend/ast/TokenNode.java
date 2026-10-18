package frontend.ast;
//叶子结点的通用模式
import frontend.lexer.Token;
import frontend.lexer.TokenType;

public class TokenNode implements AstNode {
    private final Token token;
    private final boolean output;

    public TokenNode(Token token) {
        this(token, true);
    }

    public TokenNode(Token token, boolean output) {
        this.token = token;
        this.output = output;
    }

    public Token getToken() {
        return token;
    }

    @Override
    public void appendOutput(StringBuilder sb) {
        if (output && token.getType() != TokenType.EOF) {
            sb.append(token.toLexer()).append('\n');//name+origin
        }
    }
}
