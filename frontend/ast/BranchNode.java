package frontend.ast;
//非终结符结点共同父类

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import frontend.lexer.Token;
import frontend.lexer.TokenType;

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

    public String getName() {
        return name;
    }//返回当前的文法成分

    public BranchNode getChild(String name) {
        for (AstNode child : children) {//只找直接孩子
            if (child instanceof BranchNode) {
                BranchNode node = (BranchNode) child;
                if (node.getName().equals(name)) {
                    return node;
                }
            }
        }
        return null;
    }

    public List<BranchNode> getNodes(String name) {
        List<BranchNode> nodes = new ArrayList<>();
        for (AstNode child : children) {
            if (child instanceof BranchNode) {
                BranchNode node = (BranchNode) child;
                if (node.getName().equals(name)) {
                    nodes.add(node);
                }
            }
        }
        return nodes;//返回所有
    }

    public Token getToken(TokenType type) {
        for (AstNode child : children) {
            if (child instanceof TokenNode) {
                Token token = ((TokenNode) child).getToken();
                if (token.is(type)) {
                    return token;
                }
            }
        }
        return null;//返回叶子节点
    }

    public int getLine() {//找整个成分最左边的Token
        AstNode child = children.get(0);
        if (child instanceof TokenNode) {
            return ((TokenNode) child).getToken().getLine();
        }
        return ((BranchNode) child).getLine();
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
