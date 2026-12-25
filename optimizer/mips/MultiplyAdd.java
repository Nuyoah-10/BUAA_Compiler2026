package optimizer.mips;

import frontend.semantic.ValueType;
import midend.ir.IrModule.*;
import java.util.*;
import static midend.ir.IrModule.Op.*;
import static optimizer.ir.Flow.temp;

// 展开后的点积只需要最后一个和。低 32 位和普通 int 乘加相同。
final class MultiplyAdd {
    final Map<Integer, Arg> first = new HashMap<>(), last = new HashMap<>();
    final Set<Integer> fused = new HashSet<>();

    MultiplyAdd(Fun f, int[] uses) {
        List<Integer> chain = new ArrayList<>();
        Arg seed = null, sum = null;
        for (int k = 0; k < f.code.size(); k++) {
            Ins i = f.code.get(k);
            if (i.op == ADD || i.op == SUB || i.op == INDEX || i.op == ADDRESS || i.op == LOAD) continue;
            Ins add = k + 1 < f.code.size() ? f.code.get(k + 1) : null;
            Arg acc = null;
            if (i.op == MUL && temp(i.a) && temp(i.b) && i.c.type == ValueType.INT && uses[i.c.temp] == 1
                    && add != null && add.op == ADD && add.c.type == ValueType.INT) {
                boolean left = temp(add.a) && add.a.temp == i.c.temp;
                boolean right = temp(add.b) && add.b.temp == i.c.temp;
                if (left != right) acc = left ? add.b : add.a;
            }
            if (!temp(acc) || sum == null || acc.temp != sum.temp || uses[sum.temp] != 1) {
                save(chain, seed, sum);
                chain.clear();
                seed = acc;
                sum = null;
            }
            if (acc != null) {
                chain.add(k);
                sum = add.c;
                k++;
            }
        }
        save(chain, seed, sum);
    }

    private void save(List<Integer> chain, Arg seed, Arg sum) {
        if (chain.size() < 3) return;
        first.put(chain.get(0), seed);
        fused.addAll(chain);
        last.put(chain.get(chain.size() - 1), sum);
    }
}
