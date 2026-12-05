package utils;

import error.CompileError;
import frontend.ast.AstNode;
import frontend.lexer.Token;
import frontend.lexer.TokenType;
import frontend.semantic.SemanticResult;
import frontend.semantic.symbol.Scope;
import frontend.semantic.symbol.Symbol;
import frontend.semantic.symbol.SymbolTable;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import java.util.List;

public class IOHandler {
    private static final Path INPUT_PATH = Path.of("testfile.txt");
    private static final Path LEXER_OUTPUT_PATH = Path.of("lexer.txt");
    private static final Path PARSER_OUTPUT_PATH = Path.of("parser.txt");
    private static final Path SYMBOL_OUTPUT_PATH = Path.of("symbol.txt");
    private static final Path ERROR_OUTPUT_PATH = Path.of("error.txt");
    private static final Path IR_OUTPUT_PATH = Path.of("ir.txt");
    private static final Path MIPS_OUTPUT_PATH = Path.of("mips.txt");

    //开关
    private static final boolean LEXER_OUTPUT = false;
    private static final boolean PARSER_OUTPUT = false;
    private static final boolean SYMBOL_OUTPUT = true;

    public static String readInput() throws IOException {
        return Files.readString(INPUT_PATH, StandardCharsets.UTF_8);
    }

    public static void clearOutput() throws IOException {
        Files.writeString(LEXER_OUTPUT_PATH,"",StandardCharsets.UTF_8);
        Files.writeString(PARSER_OUTPUT_PATH,"",StandardCharsets.UTF_8);
        Files.writeString(SYMBOL_OUTPUT_PATH,"",StandardCharsets.UTF_8);
        Files.writeString(ERROR_OUTPUT_PATH,"",StandardCharsets.UTF_8);
        Files.writeString(IR_OUTPUT_PATH, "", StandardCharsets.UTF_8);
        Files.writeString(MIPS_OUTPUT_PATH, "", StandardCharsets.UTF_8);
    }

    public static void writeTokens(List<Token> tokens) throws IOException {
        if (!LEXER_OUTPUT) {
            return;
        }
        try (BufferedWriter writer = Files.newBufferedWriter(LEXER_OUTPUT_PATH,StandardCharsets.UTF_8)) {
            for (Token token : tokens) {
                if (token.getType() != TokenType.EOF) {
                    writer.write(token.toLexer());
                    writer.newLine();
                }
            }
        }
    }

    public static void writeParser(AstNode root) throws IOException {
        if (!PARSER_OUTPUT) {
            return;
        }
        Files.writeString(PARSER_OUTPUT_PATH, root.toParserOutput(), StandardCharsets.UTF_8);
    }

    public static void writeSymbols(SemanticResult result) throws IOException {
        if (!SYMBOL_OUTPUT) {
            return;
        }
        try (BufferedWriter writer = Files.newBufferedWriter(SYMBOL_OUTPUT_PATH,StandardCharsets.UTF_8)) {
            for (Scope scope : result.getScopes()) {
                for (Symbol symbol: scope.getSymbols()) {
                    writer.write(symbol.toOutput());
                    writer.newLine();
                }
            }
        }
    }

    public static void writeIr(String text) throws IOException {
        Files.writeString(IR_OUTPUT_PATH, text, StandardCharsets.UTF_8);
    }

    public static void writeMips(String text) throws IOException {
        Files.writeString(MIPS_OUTPUT_PATH, text, StandardCharsets.UTF_8);
    }

    public static void writeErrors(List<CompileError> errors) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(ERROR_OUTPUT_PATH,StandardCharsets.UTF_8)) {
            for (CompileError error : errors) {
                writer.write(error.toOutput());
                writer.newLine();
            }
        }
    }
}
