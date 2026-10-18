package frontend.ast;
//非终结符结点共同父类

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class BranchNode implements AstNode {

    private final String name;
    private final Boolean output;
    private final List<AstNode> children;

    public BranchNode(String name) {
        this(name, true);
    }

    public BranchNode(String name, boolean output) {
        this.name = name;
        this.output = output;
        this.children = new ArrayList<>();
    }

    public void addChild(AstNode child) {
        if (child != null) {
            children.add(child);
        }
    }

    public List<AstNode> getChildren() {
        return Collections.unmodifiableList(children);
    }

    @Override
    public void appendOutput(StringBuilder sb) {
        for (AstNode child : children) {
            child.appendOutput(sb);
        }
        if (output) {
            sb.append('<').append(name).append('>').append('\n');
        }
    }
}
