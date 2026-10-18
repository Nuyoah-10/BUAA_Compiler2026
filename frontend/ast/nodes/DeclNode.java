package frontend.ast.nodes;
import frontend.ast.BranchNode;

public class DeclNode extends BranchNode {
    public DeclNode() {
        super("Decl",false);//constDecl或者varDecl
    }
}
