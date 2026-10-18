import error.ErrorRecorder;
import frontend.ast.nodes.CompUnitNode;
import frontend.lexer.Lexer;
import frontend.lexer.Token;
import frontend.parser.Parser;
import utils.IOHandler;

import java.io.IOException;
import java.util.List;

public class Compiler {
    public static void main(String[] args) throws IOException {
        IOHandler.clearOutput();

        String input = IOHandler.readInput();
        ErrorRecorder errorRecorder = new ErrorRecorder();
        Lexer lexer = new Lexer(input, errorRecorder);

        List<Token> tokens = lexer.getTokens();
        Parser parser = new Parser(tokens, errorRecorder);
        CompUnitNode root = parser.parseCompUnit();

        if (errorRecorder.isEmpty()) {
            IOHandler.writeParser(root);
        }
        else {
            IOHandler.writeErrors(errorRecorder.getErrors());
        }
    }
}
