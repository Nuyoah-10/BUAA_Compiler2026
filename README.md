# 编译器设计文档

> 1-3部分写于2026.10.9，一周的时间主要完成了参考编译器的阅读和理解，自己编译器总体的初步设计，以及词法分析部分的代码  
> 第4部分写于2026.10.18，完成语法分析部分  
> 第5部分写于2026.11.08，完成语义分析部分  
> 第6部分写于2026.11.28，完成代码生成一部分  

## 1. 参考编译器介绍

我主要阅读了课程提供的 `SysY-Java`，还简单了解了 `tolangc` 和 `chibicc`，还有一些github上学长学姐的代码。
`tolangc` 是面向教学的编译器示例，支持 LLVM IR、PCode 和 MIPS；`chibicc` 是小型 C 编译器，比较之下还是选择了SysY作为参考编译器，其他项目用来简单对照。
`SysY-Java`整体按照前端、中端、后端划分，
前端完成词法分析、语法分析和 AST 构建，中端完成符号表、LLVM IR 生成与优化，后端负责生成 MIPS。
整体接口也比较清晰，Lexer把输入转换为 `Token` 列表，`TokenStream` 读取、预读和回退，Parser再建立 AST；AST 和符号表继续给中端，最终由后端消费 LLVM IR

我参考了示例代码的分层、类和模块关系，并按照本年度文法和自己的代码风格调整实现。

## 2. 编译器总体设计

### 2.1 总体结构

编译器打算用下面的结构，总体依然分前中后三段：

```text
源程序
  ↓
词法分析Lexer → Token 列表
  ↓
语法分析Parser → AST
  ↓
语义分析SemanticAnalyzer → 符号表、类型信息和错误
  ↓
中间代码生成 IrGenerator → IR Module
  ↓
优化 PassManager → 优化后的 IR
  ↓
目标代码生成 Backend → MIPS
```

同时也设置错误处理，如果存在错误就停止中间代码和目标代码生成。各阶段通过接口传递结果，分别管理内部状态。

### 2.2 总体接口

| 阶段 | 计划接口 | 输入 | 输出 |
|---|---|---|---|
| 输入 | `IOHandler.readInput()` | `testfile.txt` | 源程序字符串 |
| 词法分析 | `Lexer.getTokens()` | 源程序字符串 | `List<Token>` |
| Token 管理 | `TokenStream` 的读取、预读和回退接口 | `List<Token>` | Parser 可消费的 Token 流 |
| 语法分析 | `Parser.parseCompUnit()` | `TokenStream` | AST 根节点 |
| 语义分析 | `SemanticAnalyzer.analyze()` | AST | 符号表、类型信息、错误记录 |
| IR 生成 | `IrGenerator.generate()` | AST 与语义信息 | `IrModule` |
| 优化 | `PassManager.run()` | `IrModule` | 优化后的 `IrModule` |
| 后端 | `Backend.generate()` | `IrModule` | 目标代码 |
| 输出 | `IOHandler` 的各类方法 | 阶段结果 | 对应评测文件 |

以上是总体接口规划，由 `Compiler` 负责各阶段的调用和结果传递。

### 2.3 文件树架构

```text
Compiler.java
frontend/
├── lexer/          TokenType、Token、Lexer
├── parser/         TokenStream、Parser
├── ast/            各类 AST 节点
└── semantic/       语义检查、符号表、类型信息
midend/             IR 数据结构与生成器
optimize/           各类优化 Pass
backend/            目标代码生成
error/              错误对象与统一记录器
utils/              输入输出及公共工具
```

## 3. 词法分析设计

### 3.1 编码前设计思路

词法分析阶段的任务是把 `testfile.txt` 转换成有序的 Token 列表，同时记录词法错误，整体流程设计如下：

```text
testfile.txt
    ↓ IOHandler.readInput()
源程序字符串 input
    ↓ Lexer.getTokens()
List<Token> + ErrorRecorder
    ├── 无错误 → lexer.txt
    └── 有错误 → error.txt
```

- Lexer 负责接收字符串并返回 Token 列表
- 输入输出交给 `IOHandler`
- 错误交给 `ErrorRecorder`

### 3.2 文件结构与数据结构

```text
Compiler.java                流程调度
frontend/lexer/
├── TokenType.java           Token类别
├── Token.java               单个Token
└── Lexer.java               字符扫描
error/
├── CompileError.java        一条错误
└── ErrorRecorder.java       错误集合
utils/
└── IOHandler.java           文件读写
```

我的设计中`Token`保存类别、源程序原文、实际值和行号

```java
private final TokenType type;
private final String origin;
private final Object value;
private final int line;
```

- `tokens` 使用 `ArrayList` 按出现顺序保存结果；
- 关键字使用 `Map<String, TokenType>` 查询
- 错误使用 `TreeMap<Integer, CompileError>`，自动按行号排列

### 3.3 Token分类逻辑

Token 按首字符选择扫描方法：

```java
private void scanNextToken() {
    char ch = getNowChar();
    if (isWhitespace(ch)) {
        advance();
    } else if (isIdentifierStart(ch)) {
        scanIdentifier();
    } else if (isDigit(ch)) {
        scanInteger();
    } else if (ch == '\'') {
        scanCharacter();
    } else if (ch == '"') {
        scanString();
    } else {
        scanSymbol();
    }
}
```

- 字母或下划线开头的内容先作为完整单词读取，再通过关键字表区分关键字和 `IDENFR`
- 数字、字符和字符串分别由独立方法处理
- 其余字符进入符号、分隔符或注释扫描

### 3.4 扫描主逻辑

Lexer 用 `nowIndex` 记录当前位置，`getNowChar()` 和 `lookNextchar()` 负责查看字符，`advance()` 移动位置，
主循环不断扫描直到结束：

```java
public List<Token> getTokens() {
    while (!isEnd()) {
        scanNextToken();
    }
    return new ArrayList<>(tokens);
}
```

扫描每个`Token`时先保存起始下标和行号，读取该`Token`字符，然后`substring(start, nowIndex)` 保留原文

### 3.5 错误输出

本阶段只处理单独出现的 & 或 |，
`CompileError`保存行号和类别码，`ErrorRecorder`存储错误，`Lexer`发现错误后也继续完成整个源程序的扫描。
扫描结束后，`Compiler`统一检查错误记录，没有错误时输出`lexer.txt`，有错误时输出`error.txt`

### 编码完成之后的修改

编码完成后，主要做了以下调整：

1. 把字符转义转换单独提取为 `decodeEscape()`，这样让字符常量的扫描过程只负责读取结构，转义字符的实际值由独立方法处理。
2. 单行注释和多行注释分别交给 `skipLineComment()` 和 `skipBlockComment()`，符号扫描主体更加清楚。
3. `ErrorRecorder`使用 `TreeMap` 按行号保存错误，便于最终按顺序输出。

## 4. 语法分析设计

### 4.1 编码前设计思路

语法分析接在词法分析之后，输入是 Lexer 得到的 `List<Token>`。Parser 按文法从前往后读取 Token，并把识别出的语法成分组成语法树，最后从根节点开始遍历，生成 `parser.txt` 需要的 Token 信息和 `<语法成分>`。

```text
List<Token>
    ↓ TokenStream
Parser递归分析
    ↓
CompUnitNode语法树
    ├── 无错误 → parser.txt
    └── 有错误 → error.txt
```

我采用递归下降的方式，基本上每个文法成分对应一个 `parseXxx()` 方法。例如 `parseBlock()` 分析语句块，`parseStmt()` 根据当前 Token 选择具体语句，表达式则按照 `UnaryExp`、`MulExp`、`AddExp` 等层次逐级调用。方法与文法成分一一对应，检查问题时可以直接定位到对应方法。

### 4.2 文件结构

```text
frontend/
├── lexer/                  词法分析，生成Token列表
├── parser/
│   ├── TokenStream.java    管理Token读取位置和预读
│   └── Parser.java         按文法建立语法树
└── ast/
    ├── AstNode.java        所有语法树节点的共同接口
    ├── TokenNode.java      保存一个终结符Token
    ├── BranchNode.java     保存非终结符及其子节点
    └── nodes/              各个具体语法成分节点
```

`AstNode`作为所有节点的共同类型。`TokenNode`是叶子节点，保存词法分析得到的 Token；`BranchNode`保存一组子节点，`ExpNode`、`StmtNode`等具体节点在它的基础上实现。`<BlockItem>`、`<Decl>`和`<BType>`虽然仍会建立和分析，但按题目要求不输出自己的名字。

### 4.3 Token读取和语法树输出

Parser通过 `TokenStream` 读取：

```java
current()       // 查看当前Token
peek(offset)    // 向后预读，不移动位置
consume()       // 读取当前Token并向后移动
previousLine()  // 得到上一个Token的行号
```

`TokenStream`还会在末尾补一个 `EOF`，这样预读到文件末尾时不容易发生数组越界。

语法树的输出放在节点自身的 `appendOutput()` 中。树枝节点先递归输出所有孩子，最后再输出自己的名字，自然符合“语法成分分析结束前输出名称”的顺序：

```java
for (AstNode child : children) {
    child.appendOutput(sb);
}
if (output) {
    sb.append('<').append(name).append('>').append('\n');
}
```

### 4.4 主要分析逻辑

声明、函数和语句主要根据开头的 Token 选择产生式。像全局变量和函数都可能以 `int` 或 `char` 开头，需要再向后查看标识符和左括号才能区分。`Stmt`的形式较多，我没有为每一种语句单独建立类，而是使用一个 `StmtNode`，再用 `StmtKind`记录它是赋值、if、while、return还是其他语句；`CaseStmt`是文法中单独定义的成分，因此保留独立节点。

赋值语句和表达式语句都可能以标识符开头，例如：

```c
a = 1;
func();
a[1] + 2;
```

因此增加了 `isAssignmentStart()`进行预读，确认后面是否存在赋值号，再决定调用赋值语句还是表达式语句的分析方法，预读过程不会改变实际位置。

表达式部分按优先级逐层分析。原文法中的 `AddExp`、`MulExp`等是左递归形式，不能直接照文法递归，否则会一直调用自己。实现时先分析左边第一个操作数，再用循环读取后续运算符，并不断建立新的父节点。这样既避免左递归，也能正确输出多次 `<AddExp>`、`<MulExp>`等标签。

### 4.5 错误处理

本阶段处理缺少分号、右小括号和右中括号三类错误，分别对应 `i`、`j`、`k`。我为它们单独写了三个检查方法：

```java
expectSemicolon();
expectRightParenthesis();
expectRightBracket();
```

发现缺失时记录上一个 Token 的行号，但不消耗当前 Token，相当于假设缺少的符号已经补上，再继续分析后面的内容。例如声明末尾缺少分号时，下一行的 `return`仍然会留给下一次语句分析。其他文法中必须出现、但题目没有规定错误码的 Token 由 `expect()`检查，遇到不符合的情况直接抛出异常，主要用于发现自己代码中的分析错误。

错误仍统一交给 `ErrorRecorder`，使用 `TreeMap`保证按行号输出，并使用 `putIfAbsent()`保留同一行最先记录的错误。即使词法阶段已经发现错误，Compiler仍会继续运行 Parser，最后再统一决定输出 `parser.txt`还是`error.txt`。

### 编码完成之后的修改

实际写完后，相比最开始只打算在 Parser 中直接操作 Token 下标，主要做了以下调整：

1. 单独增加了 `TokenStream`，把当前 Token、预读、移动位置和文件结束判断放到一起，Parser 中不再到处直接操作下标。
2. 最初只考虑了语法分析输出，后来增加 `AstNode`、`BranchNode`和`TokenNode`三层基础结构，让语法树既能保存 Token，也能统一递归输出，后续语义分析也可以继续使用。
3. 语句没有全部拆成独立类，而是改为 `StmtNode + StmtKind`。这样仍能区分各种语句，同时没有增加太多只有几行内容的小文件。
4. 将 `i`、`j`、`k`错误检查提取成三个方法。缺少符号时不移动 Token，避免为了恢复一个错误又跳过下一条正确语句。

### 大模型辅助与人工调整

本阶段使用大模型辅助梳理文法之间的调用关系，比较了“每种语句单独建类”和“`StmtNode + StmtKind`”两种结构。模型方案的类划分较细，我选择了后者，并按本年度文法调整节点和命名。

实际实现时，我重新按照课程给出的文法逐项核对了关键字、节点名称和输出规则，确定了节点结构；对过长或不必要的异常信息、辅助类和重复封装进行了删减，并结合测试结果调整了表达式节点的构造顺序、赋值语句判断和错误恢复。最终代码按自己的文件结构逐步编写和检查，大模型主要起到解释、提供参考思路和帮助定位问题的作用。

## 5. 语义分析设计

### 5.1 编码前设计思路

语义分析放在 `frontend/semantic/`，Parser 建好语法树后，由 `SemanticAnalyzer` 单独遍历。词法、语法、语义分析共用一个 `ErrorRecorder`，三个阶段结束后再统一决定输出。没有错误时写入 `symbol.txt`，有错误时写入 `error.txt`。

```text
Token 列表 → Parser → AST → SemanticAnalyzer → SemanticResult
                                             ├── 作用域和符号
                                             ├── 名字绑定
                                             └── 表达式类型
```

`Compiler` 负责调用，`IOHandler` 负责文件读写，输出开关也放在 `IOHandler` 中。AST 节点保存程序结构，语义检查集中在 `SemanticAnalyzer` 中。

### 5.2 文件与职责

| 文件 | 职责 |
|---|---|
| SemanticAnalyzer | 按文法遍历语法树，检查声明、表达式和语句 |
| ValueType | int、char、int[]、char[]、void 和内部 ERROR 类型 |
| ExprInfo | 表达式类型及关联的对象符号 |
| SemanticResult | 全部作用域、节点对应的符号和表达式信息 |
| BuiltinFunctions | 运行时库函数签名，不参与符号输出 |
| Symbol | 名字、类型、声明行号和作用域编号 |
| ObjectSymbol | 变量、常量、数组、形参及 const/static 属性 |
| FunctionSymbol | 函数返回类型和按顺序保存的形参类型 |
| Scope | 单个作用域及其中按声明顺序排列的符号 |
| SymbolTable | 作用域创建、退出、定义与逐级查找 |

AST 仍使用原来的子节点结构，在 `BranchNode` 中增加按文法名称查找直接子节点、按类别查找直接 Token 和取得起始行号的方法。

### 5.3 符号表与作用域

每个 `Scope` 使用 `LinkedHashMap` 保存符号，既方便按名字查询，也保留声明顺序。`SymbolTable` 保存当前作用域与全部作用域，进入新作用域时按已经创建的数量分配编号，退出时回到父作用域

全局作用域为 1，函数的形参与函数体最外层局部变量共用作用域，嵌套的 Block 再创建新作用域。switch 的分支检查单独处理，分支内部的 Block 正常创建作用域。

普通函数名放在全局作用域，先登记签名，再分析形参与函数体，因此支持自身递归。按源程序顺序分析，main 不加入符号表，但它的函数体仍创建作用域。static 变量保留所在的局部作用域。

输出时依次遍历已经按编号保存的作用域，再遍历每层的符号，因此先输出该作用域全部符号，再输出后面的作用域。输出名称由符号类型与 const/static 属性组合得到。

### 5.4 类型与语句检查

`ValueType` 只表示值类型，const/static 属于声明属性，数组名保留数组类型，下标访问得到元素类型；数组长度和下标必须为 int。算术运算要求两个操作数是相同的基本类型，char 运算仍得到 char；比较结果为 int，逻辑运算和条件表达式按 int 判断。显式转换得到目标基本类型。

赋值、初值、函数参数、返回值、printf 占位符与 case 标签都进行类型检查。函数调用先解析最近的同名符号，再检查它是否为函数，不能跳过遮蔽它的局部变量。参数数量不符报 d，类型不符报 e。

语句检查处理常量赋值 h、void 函数带值返回 f、有返回值函数末尾缺少 return 的 g、printf 参数数量 l、非法 break/continue 的 m 和重复 case/default 的 n。g 只检查函数体最后一个语句，不分析控制流。每次分析 switch 都使用独立的 case 值集合和 default 标记，按常量的实际值判断重复。

循环层数和 switch 层数分别记录。break 可以出现在两者之中，continue 必须位于循环中。嵌套结构退出时恢复各自层数。

### 5.5 错误处理与后续使用

名字不存在时报告 c，并返回内部 ERROR 类型；上层不会据此继续报告类型不匹配，但仍然分析其他操作数、实参和后续语句。重复定义报告 b 后保留原来的可见符号，重复声明的初值和重复函数的函数体仍然继续分析。

`SemanticResult` 保存节点与符号的绑定，以及各表达式的类型。后续中间代码生成直接使用保存的符号绑定和类型信息。

### 编码完成之后的修改

编码完成后，采用独立遍历语法树的方式实现语义检查，主要做了以下调整：

1. 把声明、表达式和语句的处理分别写成 `SemanticAnalyzer` 内部的方法。当前函数返回类型、循环层数和 switch 层数直接作为成员变量保存。
2. 在 `BranchNode` 中补充 `getName()`、`getChild()`、`getNodes()`、`getToken()` 和 `getLine()`。查询子节点的方法只找直接孩子，递归访问交给分析器，避免把内层声明或表达式误当作当前节点的直接组成部分，也不需要修改所有具体节点。
3. 把值类型和声明属性分开保存。`ValueType` 表示基本类型、数组类型和 void，`ObjectSymbol` 另外记录 const/static 等属性，输出时再组合成 `ConstInt`、`StaticCharArray` 等名称。这样检查表达式时不需要把这些输出名称逐个进行比较。
4. 使用 `SemanticResult` 保存节点对应的符号和表达式信息，表达式分析通过 `ExprInfo` 把类型逐层返回。库函数签名则放在 `BuiltinFunctions` 中，既能检查调用，也不会混进用户符号输出。

### 大模型辅助与人工调整

本阶段使用大模型辅助阅读语义分析要求、比较目录和符号表设计，也参考了它给出的实现方案。之后围绕各个文件的作用、方法调用顺序和具体语句继续逐项理解，例如为什么声明和定义分开处理、为什么只查直接孩子、为什么对象名出错后仍然检查下标等。

大模型方案较快地给出了整体结构，类和方法的拆分较细，最初的讲解也缺少拆分依据。我按文件功能和代码调用链逐项梳理，确定了语义模块的位置，以及在分析器中直接保存上下文的方式。

人工调整主要包括按照当前文法核对五种值类型、确认形参与函数体的作用域关系，以及 main 和库函数不参与符号输出。对语句分派、左右操作数类型读取和输出开关等问题，结合代码检查定位到具体位置后再进行修改。

## 6. 代码生成一设计

### 6.1 编码前设计思路

代码生成接在语义分析之后，目标代码选择 MIPS。我的设计是在原来的 AST 和语义信息后面增加四元式中间代码，再由后端生成汇编。前端继续负责名字和类型检查，中端负责把程序结构转换成指令，后端负责存储位置、函数调用和具体的 MIPS 指令。

```text
testfile.txt → Lexer → Parser → AST → SemanticAnalyzer
                                        ↓ SemanticResult
                                  IrGenerator → IrModule
                                        ↓
                               可选 IrOptimizer
                                        ↓
                                  MipsGenerator
                                        ↓
                                     mips.txt
```

词法、语法、语义阶段仍共用 `ErrorRecorder`。存在错误时只输出错误，不进行代码生成；没有错误时生成 `ir.txt` 和 `mips.txt`。编译器本身只读取源文件，程序的标准输入由生成的 MIPS 在 MARS 中运行时读取。

### 6.2 文件与职责

| 文件 | 职责 |
|---|---|
| midend/ir/IrModule | 保存全局对象、字符串、函数和四元式指令 |
| midend/ConstEval | 计算数组长度、常量及全局和 static 初值 |
| midend/IrGenerator | 根据 AST 和语义信息生成四元式 |
| midend/IrPrinter | 把中间代码转换成文本 |
| midend/IrOptimizer | 清理简单的冗余跳转，作为后续优化入口 |
| backend/mips/StackFrame | 计算传参区、局部对象、临时值和返回地址的位置 |
| backend/mips/MipsGenerator | 生成数据段、函数代码和系统调用 |
| Compiler | 串接前端、中间代码、可选优化和后端 |
| IOHandler | 增加 ir.txt 和 mips.txt 的清空与写入 |

中间代码的数据结构集中放在 `IrModule` 内部。`Obj` 保存对象的符号、类型、长度、存储属性和初值，`Str` 保存字符串，`Fun` 保存形参、局部对象、指令列表和临时值数量。`Arg` 表示操作数，区分立即数、对象、临时值和标签；`Ins` 保存操作码、三个操作数，以及函数调用或系统调用使用的参数列表。

这样当前阶段不需要为每一种指令再建立一个类。生成器负责建立中间代码，打印器和后端分别读取这些结构。

### 6.3 声明与常量计算

`IrGenerator` 按源程序顺序处理全局声明，再处理普通函数和 main。声明和左值直接使用 `SemanticResult` 中保存的符号绑定，通过对象符号找到对应的 `Obj`，因此同名变量在不同作用域中仍然对应不同的存储对象。

数组长度、常量初值、全局变量和 static 初值交给 `ConstEval` 计算。它递归处理数字、字符、常量引用、算术运算和显式转换，并按符号保存已经计算出的常量值。常量数组补齐未初始化的元素后再保存，后面的常量表达式可以引用这些元素。

全局变量和 static 局部变量放在数据段，没有给出初值的部分补零。static 仍使用原来的局部符号绑定，但存储位置属于全局数据，因此函数重复调用时不会重新初始化。普通局部变量分配在栈帧中，在执行到声明位置时生成初始化指令。

数组初始化逐个生成元素写入，剩余部分通过 `ZERO` 指令补零。字符数组的字符串初值使用词法阶段已经解码的字符串，按数组容量复制，空间有剩余时补零，恰好装满时不再额外增加结束字符。

### 6.4 表达式与地址处理

表达式递归生成中间代码，返回一个 `Arg`。数字和字符可以直接作为立即数，运算结果保存在临时值中。表达式类型从语义阶段取得，char 算术和转换结果保留低 8 位，比较与逻辑运算得到 int 类型的判定值。

左值的地址计算和读取分别处理：标量对象可以直接作为存储位置，数组访问先生成首地址，再通过 `INDEX` 计算元素地址；读取元素使用 `LOAD`，赋值使用 `STORE`。整个数组作为实参时传递首地址。

例如 `a[i] = x + 1`，先取得参与运算的值，生成加法结果，再计算数组元素地址，最后写入。IR 保留元素类型，后端据此确定数组步长和读写宽度。int 占 4 字节，char 占 1 字节，字符读取使用无符号扩展。

### 6.5 语句与控制流

语句仍按照 `StmtKind` 分派。if 和 while 使用标签、条件分支与无条件跳转表示，条件生成方法接收真、假两个目标标签。

`&&` 在左侧为真时才继续计算右侧，`||` 在左侧为假时才继续计算右侧，因此通过跳转保留短路行为。while 的 continue 目标为条件判断位置，break 目标为循环结束位置。

switch 只计算一次选择表达式，然后依次比较各个 case 值，匹配后跳到对应标签，没有匹配时进入 default 或结束位置。各分支的代码按原顺序排列，分支末尾没有 break 时自然进入下一个分支。

break 和 continue 的目标分别使用两个栈保存。进入 while 时同时压入两个目标，进入 switch 时只压入 break 目标，离开结构时恢复。这样 switch 中的 continue 仍能找到外层循环，而 break 总是退出最近的循环或 switch。

### 6.6 栈帧与函数调用

第一版采用固定栈帧，局部对象和临时值都在栈上保存。`StackFrame` 先预留当前函数需要的最大传参空间，再安排局部对象、临时值和 `$ra`，最后对齐栈帧大小。

所有参数统一通过栈传递，返回值放在 `$v0`。调用前先计算全部实参，把结果保存在临时槽中，再写入传参区并执行 `jal`。传参过程中不额外移动 `$sp`，因此读取原有临时值时仍使用相同的栈偏移。被调函数建立自己的栈帧后，从原栈顶对应的位置取得实参。

普通形参复制值，数组形参保存首地址。数组形参访问时先读取保存的地址，再计算下标。函数入口保存 `$ra`，各个 return 跳到统一出口，恢复返回地址和栈指针；main 的出口执行退出系统调用。递归调用时，每次调用都有独立的局部对象、临时值和返回地址。

较大的栈帧或访存偏移超出 16 位立即数范围时，先把偏移装入寄存器，再计算完整地址。

### 6.7 输入输出与优化入口

输入输出通过 MARS 系统调用完成。整数、字符和字符串输入分别使用服务号 5、12、8，输出分别使用 1、11、4。char 数组按字节存储，可以直接用于字符串系统调用。

printf 先计算所有实参，再把格式字符串拆成普通文本和 `%d`、`%c`、`%s`，按顺序输出。普通文本单独保存为数据段字符串，使用解码后的字符值生成字节序列，并在末尾添加零。

`Compiler` 中设置 `OPTIMIZE` 开关，默认关闭。开启后在 IR 生成与 MIPS 生成之间调用 `IrOptimizer.optimize()`，当前清理零长度补零操作和直接跳向下一条标签的跳转。后续可以继续在这个位置增加优化，前端和后端的调用接口保持一致。总体设计中规划的 `PassManager` 暂时没有单独实现。

### 编码完成之后的修改

实际接入后，相比最初的设计和代码方案，主要做了以下调整：

1. 区分对象的存储地址和对象保存的值，修正标量 LOAD、STORE 的地址取得方式，数组形参则读取保存的首地址。
2. 在固定栈帧中预留传参区，避免调用前移动栈指针后仍按旧偏移读取实参。形参只登记一次，防止重复分配局部空间。

### 大模型辅助与实现调整

本阶段使用大模型辅助梳理 AST 到四元式、再到 MIPS 的完整流程，调整重点包括地址和值的区别、栈上传参、数组初始化、字符存储和标签命名。实现继续复用原来的前端结构，把常量计算、IR 生成、栈帧和汇编翻译分别放在对应文件中。