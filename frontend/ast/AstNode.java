package frontend.ast;
//最底层最基础的通用接口

public interface AstNode {
    void appendOutput(StringBuilder sb);

    default String toParserOutput() {
        StringBuilder sb = new StringBuilder();
        appendOutput(sb);
        return sb.toString();
    }
}
