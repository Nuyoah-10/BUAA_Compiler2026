package error;
//单个错误
public class CompileError {
    private final int line;
    private final char code;

    public CompileError(int line, char code) {
        this.line = line;
        this.code = code;
    }

    public int getLine() {
        return line;
    }

    public char getCode() {
        return code;
    }

    public String toOutput() {
        return line + " " + code;
    }
}
