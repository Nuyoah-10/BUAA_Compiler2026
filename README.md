# 编译器设计文档

> 1-3部分写于2026.10.9，一周的时间主要完成了参考编译器的阅读和理解，自己编译器总体的初步设计，以及词法分析部分的代码

## 1. 参考编译器介绍

我主要阅读了课程提供的 `SysY-Java`，还简单了解了 `tolangc` 和 `chibicc`，还有一些github上学长学姐的代码。
`tolangc` 是面向教学的编译器示例，支持 LLVM IR、PCode 和 MIPS；`chibicc` 是小型 C 编译器，比较之下还是选择了SysY作为参考编译器，其他项目用来简单对照。
`SysY-Java`整体按照前端、中端、后端划分，
前端完成词法分析、语法分析和 AST 构建，中端完成符号表、LLVM IR 生成与优化，后端负责生成 MIPS。
整体接口也比较清晰，Lexer把输入转换为 `Token` 列表，`TokenStream` 读取、预读和回退，Parser再建立 AST；AST 和符号表继续给中端，最终由后端消费 LLVM IR

示例代码的整体分层和思路很值得借鉴，但是文法等内容还有一些代码风格需要自己适配，因此我主要参考它的类和模块关系等等。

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

同时也设置错误处理，如果存在错误就停止中间代码和目标代码生成。每个阶段都尽量避免直接访问其他阶段的内部状态，做到高内聚低耦合。

### 2.2 总体接口

| 阶段 | 计划接口 | 输入 | 输出 |
|---|---|---|---|
| 输入 | `IOHandler.readInput()` | `testfile.txt` | 源程序字符串 |
| 词法分析 | `Lexer.getTokens()` | 源程序字符串 | `List<Token>` |
| Token 管理 | `TokenStream` 的读取、预读和回退接口 | `List<Token>` | Parser 可消费的 Token 流 |
| 语法分析 | `Parser.parse()` | `TokenStream` | AST 根节点 |
| 语义分析 | `SemanticAnalyzer.analyze()` | AST | 符号表、类型信息、错误记录 |
| IR 生成 | `IrGenerator.generate()` | AST 与语义信息 | `IrModule` |
| 优化 | `PassManager.run()` | `IrModule` | 优化后的 `IrModule` |
| 后端 | `Backend.generate()` | `IrModule` | 目标代码 |
| 输出 | `IOHandler` 的各类方法 | 阶段结果 | 对应评测文件 |

以上是总体接口规划，具体类名会随实现调整，各阶段输入输出关系保持不变，由`Compiler` 负责调度流程。

### 2.3 文件树架构

```text
Compiler.java
frontend/
├── lexer/          TokenType、Token、Lexer
├── parser/         TokenStream、Parser
└── ast/            各类 AST 节点
semantic/           语义检查、符号表、类型信息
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

实际编码后，整体结构与编码前设计基本一致，只是做了以下轻微的调整：

1. 把字符转义转换单独提取为 `decodeEscape()`，这样让字符常量的扫描过程只负责读取结构，转义字符的实际值由独立方法处理。
2. 单行注释和多行注释分别交给 `skipLineComment()` 和 `skipBlockComment()`，符号扫描主体更加清楚。
3. `ErrorRecorder`使用 `TreeMap` 按行号保存错误，便于最终按顺序输出。

总体结构并没有做出什么大调整。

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

我采用递归下降的方式，基本上每个文法成分对应一个 `parseXxx()` 方法。例如 `parseBlock()` 分析语句块，`parseStmt()` 根据当前 Token 选择具体语句，表达式则按照 `UnaryExp`、`MulExp`、`AddExp` 等层次逐级调用。这样写文件会长一些，但和文法对应得比较直接，出问题时也比较容易找到位置。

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

本阶段使用大模型辅助梳理了文法之间的调用关系，比较了“每种语句单独建类”和“`StmtNode + StmtKind`”两种结构。它给出的思路能较快搭出整体框架，但有时会把类拆得过细，代码和命名也不一定完全符合本年度文法，因此不能直接以回答为准。

实际实现时，我重新按照课程给出的文法逐项核对了关键字、节点名称和输出规则，保留了自己能够理解的结构；对过长或不必要的异常信息、辅助类和重复封装进行了删减，并结合测试结果调整了表达式节点的构造顺序、赋值语句判断和错误恢复。最终代码按自己的文件结构逐步编写和检查，大模型主要起到解释、提供参考思路和帮助定位问题的作用。
