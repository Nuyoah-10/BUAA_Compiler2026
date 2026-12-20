import backend.mips.MipsGenerator;
import error.ErrorRecorder;
import frontend.ast.nodes.CompUnitNode;
import frontend.lexer.Lexer;
import frontend.lexer.Token;
import frontend.parser.Parser;
import frontend.semantic.SemanticAnalyzer;
import frontend.semantic.SemanticResult;
import midend.IrGenerator;
import midend.IrPrinter;
import midend.ir.IrModule;
import optimizer.Optimizer;
import utils.IOHandler;

import java.io.IOException;
import java.util.List;

public class Compiler {
    //竞速默认开启，关闭时使用 -Dcompiler.optimize=false
    private static final boolean OPTIMIZE =
            Boolean.parseBoolean(System.getProperty("compiler.optimize", "true"));

    public static void main(String[] args) throws IOException {
        IOHandler.clearOutput();

        String input = IOHandler.readInput();
        ErrorRecorder errorRecorder = new ErrorRecorder();
        Lexer lexer = new Lexer(input, errorRecorder);

        List<Token> tokens = lexer.getTokens();
        Parser parser = new Parser(tokens, errorRecorder);
        CompUnitNode root = parser.parseCompUnit();

        SemanticAnalyzer analyzer = new SemanticAnalyzer(errorRecorder);
        SemanticResult result = analyzer.analyze(root);
        /*
        int x
        {
            int x = 3;
        } 中端接收到不同的符号对象

         */

        if (errorRecorder.isEmpty()) {
            IOHandler.writeTokens(tokens);
            IOHandler.writeParser(root);
            IOHandler.writeSymbols(result);

            IrModule module = new IrGenerator(result).generate(root);
            if (OPTIMIZE) {
                new Optimizer().generate(module);
                return;
            }
            IOHandler.writeIr(new IrPrinter().print(module));
            IOHandler.writeMips(new MipsGenerator().generate(module));
        }
        else {
            IOHandler.writeErrors(errorRecorder.getErrors());
        }
    }
}
