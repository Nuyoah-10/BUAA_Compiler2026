package frontend.ast.nodes;

import frontend.ast.BranchNode;

public class StmtNode extends BranchNode {
    private final StmtKind kind;

    public StmtNode(StmtKind kind) {
        super("Stmt");
        this.kind = kind;
    }

    public StmtKind getKind() {
        return kind;
    }
}
