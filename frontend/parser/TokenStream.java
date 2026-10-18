package frontend.parser;
//一些频繁用到的操作，向后看两个/读两个token等等

import frontend.lexer.Token;
import frontend.lexer.TokenType;

import java.util.ArrayList;
import java.util.List;

public class TokenStream {
    private final List<Token> tokens;
    private int position;

    public TokenStream(List<Token> tokens) {
        this.tokens = new ArrayList<Token>(tokens);
        this.position = 0;
        addEofIfNeed();
    }

    private void addEofIfNeed() {
        if (!tokens.isEmpty() && tokens.get(tokens.size() - 1).is(TokenType.EOF)) {
            return;
        }
        int line = tokens.isEmpty() ? 1 : tokens.get(tokens.size() - 1).getLine();
        tokens.add(new Token(TokenType.EOF, "",null,line));
    }

    public Token current() {
        return peek(0);
    }

    public Token peek(int offset) {
        int index = position + offset;
        if (index < 0) {
            index = 0;
        }
        if (index >= tokens.size()) {
            index = tokens.size() - 1;
        }
        return tokens.get(index);
    }

    public boolean is(TokenType type) {
        return current().is(type);
    }

    public boolean is(int offset,TokenType type) {
        return peek(offset).is(type);
    }

    public Token consume() {
        Token token = current();
        if (!token.is(TokenType.EOF)) {
            position++;
        }
        return token;
    }

    public int previousLine() {
        if (position == 0) {
            return current().getLine();
        }
        return tokens.get(position - 1).getLine();
    }

    public boolean isAtEnd() {
        return is(TokenType.EOF);
    }
}
