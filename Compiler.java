import error.ErrorRecorder;
import frontend.lexer.Lexer;
import frontend.lexer.Token;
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
        if (errorRecorder.isEmpty()) {
            IOHandler.writeTokens(tokens);
        }
        else {
            IOHandler.writeErrors(errorRecorder.getErrors());
        }
    }
}