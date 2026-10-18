package frontend.ast.nodes;

import frontend.ast.BranchNode;

public class ConstDefNode extends BranchNode {
    public ConstDefNode() {
        super("ConstDef");//普通变量/一维数组
    }
}
