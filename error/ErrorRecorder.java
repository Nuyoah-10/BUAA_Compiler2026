package error;
//所有错误
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public class ErrorRecorder {
    private final Map<Integer, CompileError> errors;

    public ErrorRecorder() {
        this.errors = new TreeMap<>();
    }

    public boolean isEmpty() {
        return errors.isEmpty();
    }

    public List<CompileError> getErrors() {
        return new ArrayList<>(errors.values());
    }

    public void report(int line, char code) {
        errors.putIfAbsent(line, new CompileError(line, code));
    }
}
