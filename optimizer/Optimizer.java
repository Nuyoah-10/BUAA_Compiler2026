package optimizer;

import midend.IrOptimizer;
import midend.IrPrinter;
import midend.ir.IrModule;
import midend.ir.IrModule.Fun;
import optimizer.ir.Differences;
import optimizer.ir.Functions;
import optimizer.ir.GlobalValues;
import optimizer.ir.Guards;
import optimizer.ir.LinearCombine;
import optimizer.ir.Loops;
import optimizer.ir.Products;
import optimizer.ir.ScalarPass;
import optimizer.ir.Storage;
import optimizer.mips.OptimizedMipsGenerator;
import utils.IOHandler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class Optimizer {
    public void generate(IrModule module) throws IOException {
        Files.writeString(Path.of("ir_before.txt"), new IrPrinter().print(module), StandardCharsets.UTF_8);
        Functions functions = optimize(module);
        IOHandler.writeIr(new IrPrinter().print(module));
        IOHandler.writeMips(new OptimizedMipsGenerator().generate(module, functions.pureNames()));
    }

    private Functions optimize(IrModule module) {
        Functions functions = new Functions();
        functions.prepare(module);
        ScalarPass pass = new ScalarPass(functions.pureNames());
        for (Fun f : module.funcs) {
            new Loops(f, functions.pureNames()).run();
            Storage.promoteParameters(f);
        }
        for (int round = 0; round < 8; round++) {
            boolean changed = false;
            for (Fun f : module.funcs) {
                boolean simplified = pass.run(f);
                changed |= simplified;
                if (round == 0 || round == 2) {
                    changed |= new Products(f).run();
                    changed |= new LinearCombine(f).run();
                }
                changed |= GlobalValues.run(f, functions.pureNames());
                if (round == 0) changed |= ScalarPass.shareDivision(f);
                if (round == 1) changed |= new Differences(f).run();
                if (round == 1 || !simplified) changed |= Storage.splitArrays(f);
            }
            changed |= functions.propagateArguments(module);
            changed |= functions.foldCalls(module);
            if (round >= 1 && !changed) break;
        }
        for (Fun f : module.funcs) if (Guards.run(f)) pass.run(f);
        functions.prune(module);
        new IrOptimizer().optimize(module);
        for (Fun f : module.funcs) ScalarPass.foldOffsets(f);
        return functions;
    }
}
