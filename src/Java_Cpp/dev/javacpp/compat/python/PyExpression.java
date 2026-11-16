package dev.javacpp.compat.python;

import com.hubspot.jinjava.interpret.Context;
import com.hubspot.jinjava.interpret.JinjavaInterpreter;
import com.hubspot.jinjava.lib.exptest.ExpTest;
import com.hubspot.jinjava.lib.filter.Filter;
import com.hubspot.jinjava.lib.fn.ELFunctionDefinition;
import com.hubspot.jinjava.lib.fn.MacroFunction;
import com.hubspot.jinjava.util.ForLoop;
import dev.javacpp.python.*;
import java.lang.reflect.Method;
import java.util.*;

/**
 * Self-contained parser + evaluator for the Jinja2/Python expression language. The
 * template dialect emits {@code _cpp_py_evalb('<base64 source>')} for every expression
 * position ({{ }}, if/elif/while, set-RHS, for-iterable, do/print) so operators keep
 * Jinja2 precedence, Python truthiness/type rules and jinja2's getattr-before-getitem
 * sandbox behaviour instead of being approximated by source rewrites.
 *
 * <p>Evaluation delegates to the same helpers the EL path uses (dictGet/callm/slice/
 * pyEq/pyIn/pyCat/pyMod, PythonStrings, registered filters and EL functions) and to
 * the live JinjavaInterpreter for names, macros, filters and tests.
 */
final class PyExpression {
  private PyExpression() {}

  private static final java.util.concurrent.ConcurrentHashMap<String, Node> CACHE =
      new java.util.concurrent.ConcurrentHashMap<>();

  static PythonException error(PythonErrorType type, String detail) {
    return new PythonException(type, detail, null);
  }

  /** Entry point for '_cpp_py_evalb': decode, parse (cached), evaluate. */
  public static Object evalb(Object base64) {
    return eval(new String(Base64.getDecoder().decode(String.valueOf(base64)), java.nio.charset.StandardCharsets.UTF_8));
  }

  static Object eval(String source) {
    JinjavaInterpreter interpreter = JinjavaInterpreter.getCurrent();
    Node node = CACHE.computeIfAbsent(source, PyExpression::parse);
    Object result = node.eval(interpreter);
    if (result instanceof PythonJinjaTemplate.PyDeferredError deferred) throw deferred.error;
    return result;
  }

  // ---------------------------------------------------------------- lexer

  private static final int T_NUM = 1, T_STR = 2, T_NAME = 3, T_OP = 4, T_END = 5;

  private record Tok(int type, String text, Object literal, int pos) {}

  private static List<Tok> lex(String src) {
    List<Tok> out = new ArrayList<>();
    int i = 0, n = src.length();
    while (i < n) {
      char c = src.charAt(i);
      if (Character.isWhitespace(c)) {
        i++;
        continue;
      }
      int start = i;
      if (Character.isDigit(c)) {
        i = number(src, i, out);
        continue;
      }
      if (c == '\'' || c == '"') {
        i = quoted(src, i, out);
        continue;
      }
      if (Character.isJavaIdentifierStart(c) || c == '_') {
        int j = i + 1;
        while (j < n && Character.isJavaIdentifierPart(src.charAt(j))) j++;
        out.add(new Tok(T_NAME, src.substring(i, j), null, start));
        i = j;
        continue;
      }
      String two = i + 1 < n ? src.substring(i, i + 2) : "";
      if (two.equals("**") || two.equals("//") || two.equals("==") || two.equals("!=")
          || two.equals("<=") || two.equals(">=") || two.equals("<<") || two.equals(">>")) {
        out.add(new Tok(T_OP, two, null, start));
        i += 2;
        continue;
      }
      if ("+-*/%~<>=.,:;()[]{}|".indexOf(c) >= 0) {
        out.add(new Tok(T_OP, String.valueOf(c), null, start));
        i++;
        continue;
      }
      throw error(PythonErrorType.TEMPLATE_SYNTAX_ERROR, "unexpected '" + c + "'");
    }
    out.add(new Tok(T_END, "", null, src.length()));
    return out;
  }

  private static int number(String src, int i, List<Tok> out) {
    int n = src.length(), start = i;
    if (i + 1 < n && src.charAt(i) == '0'
        && "xXoObB".indexOf(src.charAt(i + 1)) >= 0) {
      int base =
          switch (Character.toLowerCase(src.charAt(i + 1))) {
            case 'x' -> 16;
            case 'o' -> 8;
            default -> 2;
          };
      i += 2;
      int digits = i;
      while (i < n && (Character.digit(src.charAt(i), base) >= 0 || src.charAt(i) == '_')) i++;
      if (i == digits) throw error(PythonErrorType.TEMPLATE_SYNTAX_ERROR, "invalid number literal");
      String text = src.substring(digits, i).replace("_", "");
      out.add(new Tok(T_NUM, src.substring(start, i), new java.math.BigInteger(text, base), start));
      return i;
    }
    while (i < n && (Character.isDigit(src.charAt(i)) || src.charAt(i) == '_')) i++;
    boolean isFloat = false;
    if (i < n && src.charAt(i) == '.' && i + 1 < n && Character.isDigit(src.charAt(i + 1))) {
      isFloat = true;
      i += 2;
      while (i < n && (Character.isDigit(src.charAt(i)) || src.charAt(i) == '_')) i++;
    }
    if (i < n && (src.charAt(i) == 'e' || src.charAt(i) == 'E')) {
      int j = i + 1;
      if (j < n && (src.charAt(j) == '+' || src.charAt(j) == '-')) j++;
      if (j < n && Character.isDigit(src.charAt(j))) {
        isFloat = true;
        i = j + 1;
        while (i < n && (Character.isDigit(src.charAt(i)) || src.charAt(i) == '_')) i++;
      }
    }
    String text = src.substring(start, i).replace("_", "");
    Object lit =
        isFloat ? Double.parseDouble(text) : new java.math.BigInteger(text);
    out.add(new Tok(T_NUM, src.substring(start, i), lit, start));
    return i;
  }

  private static int quoted(String src, int i, List<Tok> out) {
    char q = src.charAt(i);
    int n = src.length(), start = i++;
    // triple-quoted strings
    boolean triple = i + 1 < n && src.charAt(i) == q && src.charAt(i + 1) == q;
    if (triple) i += 2;
    StringBuilder sb = new StringBuilder();
    while (i < n) {
      char c = src.charAt(i);
      if (c == q && (!triple || (i + 2 < n && src.charAt(i + 1) == q && src.charAt(i + 2) == q))) {
        i += triple ? 3 : 1;
        out.add(new Tok(T_STR, src.substring(start, i), sb.toString(), start));
        return i;
      }
      if (c == '\\' && i + 1 < n) {
        char e = src.charAt(++i);
        switch (e) {
          case 'n' -> sb.append('\n');
          case 't' -> sb.append('\t');
          case 'r' -> sb.append('\r');
          case '0' -> sb.append('\0');
          case 'x' -> {
            if (i + 2 < n) {
              sb.append((char) Integer.parseInt(src.substring(i + 1, i + 3), 16));
              i += 2;
            }
          }
          case 'u' -> {
            if (i + 4 < n) {
              sb.append((char) Integer.parseInt(src.substring(i + 1, i + 5), 16));
              i += 4;
            }
          }
          default -> sb.append(e);
        }
        i++;
        continue;
      }
      sb.append(c);
      i++;
    }
    throw error(PythonErrorType.TEMPLATE_SYNTAX_ERROR, "unterminated string literal");
  }

  // ---------------------------------------------------------------- AST

  private interface Node {
    Object eval(JinjavaInterpreter in);
  }

  private record Lit(Object value) implements Node {
    public Object eval(JinjavaInterpreter in) {
      return value;
    }
  }

  private record Name(String name) implements Node {
    public Object eval(JinjavaInterpreter in) {
      Context ctx = in.getContext();
      Object value = ctx.get(name);
      if (value != null) return value;
      if (ctx.containsKey(name)) return PyNone.INSTANCE;
      return new PythonJinjaTemplate.Undefined("'" + name + "' is undefined");
    }
  }

  private record ListLit(List<Node> items) implements Node {
    public Object eval(JinjavaInterpreter in) {
      List<Object> out = new ArrayList<>(items.size());
      for (Node item : items) out.add(item.eval(in));
      return out;
    }
  }

  private record DictLit(List<Node> keys, List<Node> values) implements Node {
    public Object eval(JinjavaInterpreter in) {
      Map<Object, Object> out = new LinkedHashMap<>();
      for (int i = 0; i < keys.size(); i++)
        out.put(keys.get(i).eval(in), values.get(i).eval(in));
      return out;
    }
  }

  private record TupleLit(List<Node> items) implements Node {
    public Object eval(JinjavaInterpreter in) {
      List<Object> out = new ArrayList<>(items.size());
      for (Node item : items) out.add(item.eval(in));
      return PyTuple.wrap(out);
    }
  }

  private record Attr(Node base, String name) implements Node {
    public Object eval(JinjavaInterpreter in) {
      Object value = base.eval(in);
      if (value instanceof ForLoop loop) return loopAttr(loop, name, in);
      return PythonJinjaTemplate.dictGet(value, name);
    }
  }

  private record Index(Node base, Node key) implements Node {
    public Object eval(JinjavaInterpreter in) {
      return PythonJinjaTemplate.index(base.eval(in), key.eval(in));
    }
  }

  private record Slice(Node base, Node lo, Node hi, Node st) implements Node {
    public Object eval(JinjavaInterpreter in) {
      return PythonJinjaTemplate.slice(
          base.eval(in),
          lo == null ? null : lo.eval(in),
          hi == null ? null : hi.eval(in),
          st == null ? null : st.eval(in));
    }
  }

  private record Call(Node callee, List<Node> args, List<String> kwNames, List<Node> kwValues)
      implements Node {
    public Object eval(JinjavaInterpreter in) {
      Object[] argv = new Object[args.size()];
      for (int i = 0; i < args.size(); i++) argv[i] = args.get(i).eval(in);
      Map<String, Object> kwargs = new LinkedHashMap<>();
      for (int i = 0; i < kwNames.size(); i++)
        kwargs.put(kwNames.get(i), kwValues.get(i).eval(in));
      // method call 'base.name(args)' goes through the sandbox dispatcher
      if (callee instanceof Attr attr) {
        Object base = attr.base.eval(in);
        if (base instanceof ForLoop loop) return loopCall(loop, attr.name, argv, in);
        Object[] withName = new Object[argv.length + 2];
        withName[0] = base;
        withName[1] = attr.name;
        System.arraycopy(argv, 0, withName, 2, argv.length);
        return PythonJinjaTemplate.callm(withName);
      }
      Object fn;
      // a bare-name callee may be a template global (range/namespace/len) rather
      // than a context value.
      if (callee instanceof Name n) {
        Object v = in.getContext().get(n.name());
        if (v == null || v instanceof PythonJinjaTemplate.Undefined) {
          Method global = GLOBALS.get(n.name());
          if (global != null) v = global;
          else {
            ELFunctionDefinition def = in.getContext().getFunction(n.name());
            if (def != null) v = def;
          }
        }
        fn =
            v == null
                ? new PythonJinjaTemplate.Undefined("'" + n.name() + "' is undefined")
                : v;
      } else {
        fn = callee.eval(in);
      }
      return callValue(fn, argv, kwargs, in);
    }
  }

  /** Template globals the EL path registered on the engine, reflected for direct calls. */
  private static final Map<String, Method> GLOBALS = new HashMap<>();

  static {
    try {
      GLOBALS.put("range", PythonJinjaTemplate.class.getMethod("range", Object[].class));
      GLOBALS.put(
          "namespace", PythonJinjaTemplate.class.getMethod("namespace", Object[].class));
      GLOBALS.put(
          "raise_exception",
          PythonJinjaTemplate.class.getMethod("raiseException", Object.class));
      GLOBALS.put(
          "strftime_now", PythonJinjaTemplate.class.getMethod("strftimeNow", String.class));
      GLOBALS.put("len", PythonJinjaTemplate.class.getMethod("pyLen", Object.class));
    } catch (NoSuchMethodException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private record FilterCall(Node base, String name, List<Node> args, List<String> kwNames,
      List<Node> kwValues) implements Node {
    public Object eval(JinjavaInterpreter in) {
      Object value = base.eval(in);
      // 'x|default(y)' must catch a missing attribute like jinja2's undefined.
      if (value instanceof PythonJinjaTemplate.PyDeferredError d)
        value = new PythonJinjaTemplate.Undefined(d.error.getMessage());
      Filter filter = in.getContext().getFilter(name);
      if (filter == null)
        throw error(PythonErrorType.UNDEFINED_ERROR, "No filter named '" + name + "'");
      Object[] argv = new Object[args.size()];
      for (int i = 0; i < args.size(); i++) argv[i] = args.get(i).eval(in);
      Map<String, Object> kwargs = new LinkedHashMap<>();
      for (int i = 0; i < kwNames.size(); i++)
        kwargs.put(kwNames.get(i), kwValues.get(i).eval(in));
      return filter.filter(value, in, argv, kwargs);
    }
  }

  private record TestCall(Node base, String name, List<Node> args, boolean negated)
      implements Node {
    public Object eval(JinjavaInterpreter in) {
      Object value = base.eval(in);
      Object[] argv = new Object[args.size()];
      for (int i = 0; i < args.size(); i++) argv[i] = args.get(i).eval(in);
      boolean result = applyTest(name, value, argv, in);
      return negated != result;
    }
  }

  private record Unary(String op, Node operand) implements Node {
    public Object eval(JinjavaInterpreter in) {
      Object v = operand.eval(in);
      return switch (op) {
        case "-" -> neg(v);
        case "+" -> pos(v);
        default -> !Py.truth(v);
      };
    }
  }

  private record Binary(String op, Node left, Node right) implements Node {
    public Object eval(JinjavaInterpreter in) {
      Object l = left.eval(in);
      Object r = right.eval(in);
      return switch (op) {
        case "+" -> add(l, r);
        case "-" -> sub(l, r);
        case "*" -> mul(l, r);
        case "/" -> PythonJinjaTemplate.pyTrueDiv(l, r);
        case "//" -> PythonJinjaTemplate.pyFloorDiv(l, r);
        case "%" -> PythonJinjaTemplate.pyMod(l, r);
        case "**" -> pow(l, r);
        case "~" -> PythonJinjaTemplate.pyCat(l, r);
        default -> throw error(PythonErrorType.TEMPLATE_SYNTAX_ERROR, "unexpected operator " + op);
      };
    }
  }

  private record Compare(List<String> ops, List<Node> operands) implements Node {
    public Object eval(JinjavaInterpreter in) {
      Object prev = operands.get(0).eval(in);
      for (int i = 0; i < ops.size(); i++) {
        Object next = operands.get(i + 1).eval(in);
        boolean ok =
            switch (ops.get(i)) {
              case "==" -> Py.equal(unnone(prev), unnone(next));
              case "!=" -> !Py.equal(unnone(prev), unnone(next));
              case "<" -> compare(prev, next) < 0;
              case "<=" -> compare(prev, next) <= 0;
              case ">" -> compare(prev, next) > 0;
              case ">=" -> compare(prev, next) >= 0;
              case "in" -> truth(PythonJinjaTemplate.pyIn(prev, next));
              default -> !truth(PythonJinjaTemplate.pyIn(prev, next)); // "not in"
            };
        if (!ok) return false;
        prev = next;
      }
      return true;
    }
  }

  private record And(Node left, Node right) implements Node {
    public Object eval(JinjavaInterpreter in) {
      Object l = left.eval(in);
      return Py.truth(l) ? right.eval(in) : l;
    }
  }

  private record Or(Node left, Node right) implements Node {
    public Object eval(JinjavaInterpreter in) {
      Object l = left.eval(in);
      return Py.truth(l) ? l : right.eval(in);
    }
  }

  private record Ternary(Node cond, Node onTrue, Node onFalse) implements Node {
    public Object eval(JinjavaInterpreter in) {
      return Py.truth(cond.eval(in)) ? onTrue.eval(in) : onFalse.eval(in);
    }
  }

  // ---------------------------------------------------------------- parser

  private static Node parse(String source) {
    return new Parser(lex(source)).expression();
  }

  private static final class Parser {
    private final List<Tok> toks;
    private int pos;

    Parser(List<Tok> toks) {
      this.toks = toks;
    }

    private Tok peek() {
      return toks.get(pos);
    }

    private Tok take() {
      return toks.get(pos++);
    }

    private boolean is(String text) {
      return peek().text.equals(text);
    }

    private boolean at(String text) {
      if (is(text)) {
        pos++;
        return true;
      }
      return false;
    }

    private Tok expect(String text) {
      if (!is(text))
          throw error(
              PythonErrorType.TEMPLATE_SYNTAX_ERROR,
              "expected '" + text + "', got '" + peek().text + "'");
      return take();
    }

    private boolean isName(String word) {
      return peek().type == T_NAME && peek().text.equals(word);
    }

    private boolean atName(String word) {
      if (isName(word)) {
        pos++;
        return true;
      }
      return false;
    }

    Node expression() {
      Node node = ternary();
      if (peek().type != T_END)
          throw error(
              PythonErrorType.TEMPLATE_SYNTAX_ERROR, "unexpected token '" + peek().text + "'");
      return node;
    }

    private Node ternary() {
      Node condition = or();
      if (isName("if")) {
        take();
        Node cond = or();
        if (!isName("else"))
            throw error(PythonErrorType.TEMPLATE_SYNTAX_ERROR, "expected 'else'");
        take();
        return new Ternary(cond, condition, ternary());
      }
      return condition;
    }

    private Node or() {
      Node left = and();
      while (isName("or")) {
        take();
        left = new Or(left, and());
      }
      return left;
    }

    private Node and() {
      Node left = notExpr();
      while (isName("and")) {
        take();
        left = new And(left, notExpr());
      }
      return left;
    }

    private Node notExpr() {
      if (atName("not")) return new Unary("not", notExpr());
      return comparison();
    }

    private Node comparison() {
      Node left = concat();
      List<String> ops = new ArrayList<>();
      List<Node> operands = new ArrayList<>();
      operands.add(left);
      while (true) {
        if (isName("in")) {
          take();
          ops.add("in");
          operands.add(concat());
        } else if (isName("not") && peek2Name("in")) {
          take();
          take();
          ops.add("not in");
          operands.add(concat());
        } else if (isName("is")) {
          take();
          boolean negated = atName("not");
          Tok test = take();
          if (test.type != T_NAME)
              throw error(PythonErrorType.TEMPLATE_SYNTAX_ERROR, "expected test name");
          List<Node> targs = new ArrayList<>();
          if (at("(")) {
            while (!is(")")) {
              targs.add(ternary());
              if (!at(",")) break;
            }
            expect(")");
          } else if (peek().type == T_NUM || peek().type == T_STR
              || (peek().type == T_NAME
                  && !Set.of("and", "or", "if", "else", "in", "is", "not").contains(peek().text))
              || is("-") || is("+") || is("[") || is("{")) {
            // 'x is divisibleby 3' - jinja2 allows a bare test argument.
            targs.add(concat());
          }
          if (!ops.isEmpty()) {
            left = new Compare(ops, operands);
            ops = new ArrayList<>();
            operands = new ArrayList<>();
          }
          left = new TestCall(left, test.text, targs, negated);
          operands = new ArrayList<>();
          operands.add(left);
        } else if (is("==") || is("!=") || is("<") || is("<=") || is(">") || is(">=")) {
          ops.add(take().text);
          operands.add(concat());
        } else break;
      }
      if (ops.isEmpty()) return left;
      return new Compare(ops, operands);
    }

    private boolean peek2Name(String word) {
      return pos + 1 < toks.size()
          && toks.get(pos + 1).type == T_NAME
          && toks.get(pos + 1).text.equals(word);
    }

    private Node concat() {
      Node left = addsub();
      while (is("~")) {
        take();
        left = new Binary("~", left, addsub());
      }
      return left;
    }

    private Node addsub() {
      Node left = muldiv();
      while (is("+") || is("-")) {
        left = new Binary(take().text, left, muldiv());
      }
      return left;
    }

    private Node muldiv() {
      Node left = power();
      while (is("*") || is("/") || is("//") || is("%")) {
        left = new Binary(take().text, left, power());
      }
      return left;
    }

    private Node power() {
      // jinja2 '**' is left-associative and binds looser than unary '-'/'+'.
      Node left = unary();
      while (is("**")) {
        take();
        left = new Binary("**", left, unary());
      }
      return left;
    }

    private Node unary() {
      if (is("-") || is("+")) {
        return new Unary(take().text, unary());
      }
      return postfix();
    }

    private Node postfix() {
      Node node = atom();
      while (true) {
        if (is(".")) {
          take();
          Tok name = take();
          if (name.type != T_NAME)
              throw error(PythonErrorType.TEMPLATE_SYNTAX_ERROR, "expected name or number");
          if (is("(")) {
            node = new Call(new Attr(node, name.text), args(), kwNames, kwValues);
          } else {
            node = new Attr(node, name.text);
          }
        } else if (is("[")) {
          take();
          node = subscript(node);
        } else if (is("(")) {
          node = new Call(node, args(), kwNames, kwValues);
        } else if (is("|")) {
          take();
          node = filterTail(node);
        } else break;
      }
      return node;
    }

    private List<String> kwNames = new ArrayList<>();
    private List<Node> kwValues = new ArrayList<>();

    private List<Node> args() {
      kwNames = new ArrayList<>();
      kwValues = new ArrayList<>();
      List<Node> argv = new ArrayList<>();
      expect("(");
      while (!is(")")) {
        if (peek().type == T_NAME
            && pos + 1 < toks.size()
            && toks.get(pos + 1).text.equals("=")) {
          kwNames.add(take().text);
          take();
          kwValues.add(ternary());
        } else {
          argv.add(ternary());
        }
        if (!at(",")) break;
      }
      expect(")");
      return argv;
    }

    private Node filterTail(Node base) {
      Tok name = take();
      if (name.type != T_NAME)
          throw error(PythonErrorType.TEMPLATE_SYNTAX_ERROR, "expected a filter");
      List<Node> argv = List.of();
      kwNames = new ArrayList<>();
      kwValues = new ArrayList<>();
      if (is("(")) {
        argv = args();
      }
      return new FilterCall(base, name.text, argv, kwNames, kwValues);
    }

    private Node subscript(Node base) {
      // x[i], x[a:b], x[a:b:c], x[:] with optional parts
      if (is(":") || peek().type == T_END) {
        Node hi = is("]") ? null : null;
        return sliceNode(base, null, hi);
      }
      Node first = ternary();
      if (is(":")) return sliceNode(base, first, null);
      expect("]");
      return new Index(base, first);
    }

    private Node sliceNode(Node base, Node lo, Node hi) {
      take(); // ':'
      if (!is(":") && !is("]")) hi = ternary();
      if (is(":")) {
        take();
        Node step = is("]") ? null : ternary();
        expect("]");
        return new Slice(base, lo, hi, step);
      }
      expect("]");
      return new Slice(base, lo, hi, null);
    }

    private Node atom() {
      Tok tok = take();
      switch (tok.type) {
        case T_NUM, T_STR -> {
          return new Lit(tok.literal);
        }
        case T_NAME -> {
          return switch (tok.text) {
            case "none", "None" -> new Lit(PyNone.INSTANCE);
            case "true", "True" -> new Lit(Boolean.TRUE);
            case "false", "False" -> new Lit(Boolean.FALSE);
            default -> new Name(tok.text);
          };
        }
        default -> {}
      }
      if (tok.text.equals("(")) {
        if (at(")")) return new TupleLit(List.of());
        Node first = ternary();
        if (at(",")) {
          List<Node> items = new ArrayList<>();
          items.add(first);
          while (!is(")")) {
            items.add(ternary());
            if (!at(",")) break;
          }
          expect(")");
          return new TupleLit(items);
        }
        expect(")");
        return first;
      }
      if (tok.text.equals("[")) {
        List<Node> items = new ArrayList<>();
        while (!is("]")) {
          items.add(ternary());
          if (!at(",")) break;
        }
        expect("]");
        return new ListLit(items);
      }
      if (tok.text.equals("{")) {
        List<Node> keys = new ArrayList<>(), values = new ArrayList<>();
        while (!is("}")) {
          keys.add(ternary());
          expect(":");
          values.add(ternary());
          if (!at(",")) break;
        }
        expect("}");
        return new DictLit(keys, values);
      }
      throw error(PythonErrorType.TEMPLATE_SYNTAX_ERROR, "unexpected '" + tok.text + "'");
    }
  }

  // ---------------------------------------------------------------- eval helpers

  private static Object unnone(Object v) {
    return PythonJinjaTemplate.unnone(v);
  }

  private static boolean truth(Object v) {
    if (v instanceof PythonJinjaTemplate.PyDeferredError deferred) throw deferred.error;
    return Py.truth(v);
  }

  private static Object loopAttr(ForLoop loop, String name, JinjavaInterpreter in) {
    return switch (name) {
      case "index" -> (long) loop.getIndex();
      case "index0" -> (long) loop.getIndex0();
      case "revindex" -> (long) loop.getRevindex();
      case "revindex0" -> (long) loop.getRevindex0();
      case "first" -> loop.isFirst();
      case "last" -> loop.isLast();
      case "length" -> (long) loop.getLength();
      case "depth" -> (long) loop.getDepth();
      case "depth0" -> (long) loop.getDepth0();
      case "even" -> loop.getIndex() % 2 == 0;
      case "odd" -> loop.getIndex() % 2 == 1;
      case "previtem", "nextitem", "cycle", "changed", "counter", "revcounter" ->
          PythonJinjaTemplate.Undefined.INSTANCE;
      default -> PythonJinjaTemplate.Undefined.INSTANCE;
    };
  }

  private static Object loopCall(
      ForLoop loop, String name, Object[] args, JinjavaInterpreter in) {
    if ("cycle".equals(name)) return loop.cycle(args);
    throw error(
        PythonErrorType.UNDEFINED_ERROR,
        "'ForLoop object' has no attribute '" + name + "'");
  }

  private static Object callValue(
      Object fn, Object[] args, Map<String, Object> kwargs, JinjavaInterpreter in) {
    if (fn instanceof PythonJinjaTemplate.PyDeferredError deferred) throw deferred.error;
    if (fn instanceof PythonJinjaTemplate.Undefined undefined) {
      throw error(
          PythonErrorType.UNDEFINED_ERROR,
          undefined.hint != null ? undefined.hint : "object has no attribute");
    }
    if (fn instanceof MacroFunction macro) {
      Object[] argv = args;
      if (!kwargs.isEmpty()) {
        argv = new Object[args.length + 1];
        System.arraycopy(args, 0, argv, 0, args.length);
        argv[args.length] = kwargs;
      }
      return macro.evaluate(argv);
    }
    if (fn instanceof Method global) {
      try {
        if (global.isVarArgs()) {
          int fixed = global.getParameterCount() - 1;
          Object[] rest = new Object[Math.max(0, args.length - fixed + (kwargs.isEmpty() ? 0 : 1))];
          System.arraycopy(args, fixed, rest, 0, args.length - fixed);
          if (!kwargs.isEmpty()) rest[rest.length - 1] = kwargs;
          Object[] packed = new Object[global.getParameterCount()];
          System.arraycopy(args, 0, packed, 0, Math.min(fixed, args.length));
          packed[fixed] = rest;
          return global.invoke(null, packed);
        }
        return global.invoke(null, args);
      } catch (Exception e) {
        Throwable cause =
            e instanceof java.lang.reflect.InvocationTargetException it ? it.getCause() : e;
        if (cause instanceof PythonException pe) throw pe;
        throw error(PythonErrorType.TYPE_ERROR, String.valueOf(cause));
      }
    }
    if (fn instanceof PythonJinjaTemplate.PyMethod method) {
      Object[] argv = new Object[args.length + 2];
      argv[0] = method.base;
      argv[1] = method.name;
      System.arraycopy(args, 0, argv, 2, args.length);
      return PythonJinjaTemplate.callm(argv);
    }
    if (fn instanceof ELFunctionDefinition def) {
      try {
        Method m = def.getMethod();
        if (m.isVarArgs()) {
          Object[] packed = new Object[m.getParameterCount()];
          int fixed = m.getParameterCount() - 1;
          System.arraycopy(args, 0, packed, 0, Math.min(fixed, args.length));
          Object[] rest = new Object[Math.max(0, args.length - fixed)];
          if (args.length > fixed) System.arraycopy(args, fixed, rest, 0, rest.length);
          packed[fixed] = rest;
          return m.invoke(null, packed);
        }
        return m.invoke(null, args);
      } catch (PythonException e) {
        throw e;
      } catch (Exception e) {
        Throwable cause = e instanceof java.lang.reflect.InvocationTargetException it ? it.getCause() : e;
        if (cause instanceof PythonException pe) throw pe;
        throw error(PythonErrorType.TYPE_ERROR, String.valueOf(cause));
      }
    }
    String type = Py.typeName(fn);
    throw error(PythonErrorType.TYPE_ERROR, "'" + type + "' object is not callable");
  }

  private static boolean applyTest(
      String name, Object value, Object[] args, JinjavaInterpreter in) {
    switch (name) {
      case "defined" -> {
        return PythonJinjaTemplate.pyDefined(value) == Boolean.TRUE
            || !(value instanceof PythonJinjaTemplate.Undefined) && value != null;
      }
      case "undefined" -> {
        return value instanceof PythonJinjaTemplate.Undefined || value == null;
      }
      case "none" -> {
        return unnone(value) == null;
      }
      case "true" -> {
        return Boolean.TRUE.equals(unnone(value));
      }
      case "false" -> {
        return Boolean.FALSE.equals(unnone(value));
      }
      case "string" -> {
        return truth(PythonJinjaTemplate.pyIsStr(value));
      }
      case "number" -> {
        return truth(PythonJinjaTemplate.pyIsNum(value));
      }
      case "integer", "int" -> {
        return truth(PythonJinjaTemplate.pyIsInt(value));
      }
      case "float" -> {
        return truth(PythonJinjaTemplate.pyIsFloat(value));
      }
      case "iterable" -> {
        return truth(PythonJinjaTemplate.pyIsIter(value));
      }
      case "sequence" -> {
        return truth(PythonJinjaTemplate.pyIsSeq(value));
      }
      case "mapping" -> {
        return truth(PythonJinjaTemplate.pyIsMap(value));
      }
      case "boolean" -> {
        return truth(PythonJinjaTemplate.pyIsBool(value));
      }
      case "sameas" -> {
        Object other = args.length > 0 ? args[0] : null;
        return Py.equal(unnone(value), unnone(other));
      }
      case "divisibleby" -> {
        Object n = args.length > 0 ? args[0] : null;
        Object r = PythonJinjaTemplate.pyMod(value, n);
        return Py.equal(unnone(r), 0L) || Py.equal(unnone(r), 0.0);
      }
      case "eq", "equalto" -> {
        return Py.equal(unnone(value), unnone(arg0(args)));
      }
      case "ne" -> {
        return !Py.equal(unnone(value), unnone(arg0(args)));
      }
      case "lt", "lessthan" -> {
        return compare(value, arg0(args)) < 0;
      }
      case "le" -> {
        return compare(value, arg0(args)) <= 0;
      }
      case "gt", "greaterthan" -> {
        return compare(value, arg0(args)) > 0;
      }
      case "ge" -> {
        return compare(value, arg0(args)) >= 0;
      }
      case "in" -> {
        return truth(PythonJinjaTemplate.pyIn(value, arg0(args)));
      }
      case "even" -> {
        return truth(PythonJinjaTemplate.pyMod(value, 2L)) && Py.equal(unnone(PythonJinjaTemplate.pyMod(value, 2L)), 0L);
      }
      case "odd" -> {
        return Py.equal(unnone(PythonJinjaTemplate.pyMod(value, 2L)), 1L);
      }
      case "lower" -> {
        return truth(PythonStrings.apply("islower", value, new Object[0]));
      }
      case "upper" -> {
        return truth(PythonStrings.apply("isupper", value, new Object[0]));
      }
      case "callable" -> {
        return value instanceof MacroFunction
            || value instanceof ELFunctionDefinition
            || value instanceof PythonJinjaTemplate.PyMethod;
      }
      case "filter" -> {
        return in.getContext().getFilter(String.valueOf(arg0(args))) != null;
      }
      case "test" -> {
        return in.getContext().getExpTest(String.valueOf(arg0(args))) != null;
      }
      default -> {
        ExpTest test = in.getContext().getExpTest(name);
        if (test != null) return test.evaluate(value, in, args);
        throw error(PythonErrorType.UNDEFINED_ERROR, "No test named '" + name + "'");
      }
    }
  }

  private static Object arg0(Object[] args) {
    return args.length > 0 ? args[0] : null;
  }

  private static boolean isInt(Object v) {
    v = unnone(v);
    return v instanceof Byte || v instanceof Short || v instanceof Integer || v instanceof Long
        || v instanceof java.math.BigInteger;
  }

  private static boolean isNum(Object v) {
    return isInt(v) || unnone(v) instanceof Double || unnone(v) instanceof Float;
  }

  private static java.math.BigInteger toBig(Object v) {
    v = unnone(v);
    if (v instanceof java.math.BigInteger b) return b;
    if (v instanceof Boolean b) return b ? java.math.BigInteger.ONE : java.math.BigInteger.ZERO;
    return java.math.BigInteger.valueOf(((Number) v).longValue());
  }

  private static double toD(Object v) {
    v = unnone(v);
    if (v instanceof Boolean b) return b ? 1.0 : 0.0;
    return ((Number) v).doubleValue();
  }

  private static Object numResult(java.math.BigInteger v) {
    return v.bitLength() < 63 ? v.longValue() : v;
  }

  private static PythonException typeErr(String op, Object l, Object r) {
    return error(
        PythonErrorType.TYPE_ERROR,
        "unsupported operand type(s) for "
            + op
            + ": '"
            + Py.typeName(l)
            + "' and '"
            + Py.typeName(r)
            + "'");
  }

  private static PythonException undef(Object v) {
    if (v instanceof PythonJinjaTemplate.PyDeferredError d) throw d.error;
    if (v instanceof PythonJinjaTemplate.Undefined u)
      return error(
          PythonErrorType.UNDEFINED_ERROR,
          u.hint != null ? u.hint : "object has no attribute");
    if (v == null)
      return error(PythonErrorType.UNDEFINED_ERROR, "'None' has no attribute");
    return null;
  }

  private static Object add(Object l, Object r) {
    if (undef(l) != null) throw undef(l);
    if (undef(r) != null) throw undef(r);
    Object a = unnone(l), b = unnone(r);
    if (a instanceof CharSequence ca && b instanceof CharSequence cb)
      return ca.toString() + cb;
    if (a instanceof CharSequence && !(b instanceof CharSequence))
      throw error(
          PythonErrorType.TYPE_ERROR,
          "can only concatenate str (not \"" + Py.typeName(b) + "\") to str");
    if (!(a instanceof CharSequence) && b instanceof CharSequence) throw typeErr("+", a, b);
    if (a instanceof List<?> la && b instanceof List<?> lb) {
      List<Object> out = new ArrayList<>(la.size() + lb.size());
      out.addAll(la);
      out.addAll(lb);
      return out;
    }
    if (a instanceof dev.javacpp.python.PyTuple<?> ta && b instanceof dev.javacpp.python.PyTuple<?> tb) {
      List<Object> out = new ArrayList<>(ta.size() + tb.size());
      ta.forEach(out::add);
      tb.forEach(out::add);
      return dev.javacpp.python.PyTuple.wrap(out);
    }
    if (isInt(a) && isInt(b)) return numResult(toBig(a).add(toBig(b)));
    if (isNum(a) && isNum(b)) return toD(a) + toD(b);
    throw typeErr("+", a, b);
  }

  private static Object sub(Object l, Object r) {
    if (undef(l) != null) throw undef(l);
    if (undef(r) != null) throw undef(r);
    Object a = unnone(l), b = unnone(r);
    if (isInt(a) && isInt(b)) return numResult(toBig(a).subtract(toBig(b)));
    if (isNum(a) && isNum(b)) return toD(a) - toD(b);
    throw typeErr("-", a, b);
  }

  private static Object mul(Object l, Object r) {
    if (undef(l) != null) throw undef(l);
    if (undef(r) != null) throw undef(r);
    Object a = unnone(l), b = unnone(r);
    if (a instanceof CharSequence s && isInt(b)) return repeat(s.toString(), toBig(b).intValue());
    if (isInt(a) && b instanceof CharSequence s) return repeat(s.toString(), toBig(a).intValue());
    if (a instanceof List<?> list && isInt(b)) return repeatList(list, toBig(b).intValue());
    if (isInt(a) && b instanceof List<?> list) return repeatList(list, toBig(a).intValue());
    if (a instanceof dev.javacpp.python.PyTuple<?> t && isInt(b))
      return dev.javacpp.python.PyTuple.wrap(repeatList(t, toBig(b).intValue()));
    if (isInt(a) && b instanceof dev.javacpp.python.PyTuple<?> t)
      return dev.javacpp.python.PyTuple.wrap(repeatList(t, toBig(a).intValue()));
    if (isInt(a) && isInt(b)) return numResult(toBig(a).multiply(toBig(b)));
    if (isNum(a) && isNum(b)) return toD(a) * toD(b);
    throw typeErr("*", a, b);
  }

  private static String repeat(String s, int n) {
    if (n <= 0) return "";
    return s.repeat(n);
  }

  private static List<Object> repeatList(List<?> list, int n) {
    if (n <= 0) return new ArrayList<>();
    List<Object> out = new ArrayList<>(list.size() * n);
    for (int i = 0; i < n; i++) out.addAll(list);
    return out;
  }

  private static Object neg(Object v) {
    if (undef(v) != null) throw undef(v);
    Object a = unnone(v);
    if (a instanceof Boolean b) return (long) (b ? -1 : 0);
    if (a instanceof java.math.BigInteger b) return numResult(b.negate());
    if (isInt(a)) return numResult(toBig(a).negate());
    if (a instanceof Double || a instanceof Float) return -toD(a);
    throw typeErr("-", a, a);
  }

  private static Object pos(Object v) {
    Object a = unnone(v);
    if (isNum(a)) return a instanceof Boolean ? (Boolean.TRUE.equals(a) ? 1L : 0L) : a;
    throw typeErr("+", a, a);
  }

  private static Object pow(Object l, Object r) {
    if (undef(l) != null) throw undef(l);
    if (undef(r) != null) throw undef(r);
    Object a = unnone(l), b = unnone(r);
    if (isInt(a) && isInt(b)) {
      java.math.BigInteger base = toBig(a), exp = toBig(b);
      if (exp.signum() >= 0) return numResult(base.pow(exp.intValue()));
      return Math.pow(base.doubleValue(), exp.doubleValue());
    }
    if (isNum(a) && isNum(b)) {
      double base = toD(a), exp = toD(b);
      if (base < 0 && exp != Math.rint(exp)) {
        // (-8) ** (1/3) -> complex result like CPython
        double mag = Math.pow(-base, exp);
        double ang = Math.PI * exp;
        return new PyComplex(mag * Math.cos(ang), mag * Math.sin(ang));
      }
      return Math.pow(base, exp);
    }
    throw typeErr("** or pow()", a, b);
  }

  private static int compare(Object l, Object r) {
    if (undef(l) != null) throw undef(l);
    if (undef(r) != null) throw undef(r);
    Object a = unnone(l), b = unnone(r);
    if (isNum(a) && isNum(b)) {
      if (isInt(a) && isInt(b)) return toBig(a).compareTo(toBig(b));
      return Double.compare(toD(a), toD(b));
    }
    if (a instanceof CharSequence ca && b instanceof CharSequence cb)
      return ca.toString().compareTo(cb.toString());
    if (a instanceof List<?> la && b instanceof List<?> lb) {
      int n = Math.min(la.size(), lb.size());
      for (int i = 0; i < n; i++) {
        int c = compare(la.get(i), lb.get(i));
        if (c != 0) return c;
      }
      return Integer.compare(la.size(), lb.size());
    }
    if (a instanceof dev.javacpp.python.PyTuple<?> ta && b instanceof dev.javacpp.python.PyTuple<?> tb) {
      int n = Math.min(ta.size(), tb.size());
      for (int i = 0; i < n; i++) {
        int c = compare(ta.get(i), tb.get(i));
        if (c != 0) return c;
      }
      return Integer.compare(ta.size(), tb.size());
    }
    throw error(
        PythonErrorType.TYPE_ERROR,
        "'<' not supported between instances of '"
            + Py.typeName(a)
            + "' and '"
            + Py.typeName(b)
            + "'");
  }

  /**
   * Python 'for x in' iteration: dicts yield keys, strings yield chars, scalars
   * raise TypeError. Materializes to a List so jinjava's ForLoop reports
   * loop.length/revindex correctly.
   */
  public static Object pyIter(Object value) {
    Object v = unnone(value);
    if (v instanceof Map<?, ?> map) return new ArrayList<>(map.keySet());
    if (v instanceof CharSequence s) return chars(s.toString());
    if (v instanceof Iterator<?> it) {
      List<Object> out = new ArrayList<>();
      it.forEachRemaining(out::add);
      return out;
    }
    if (v instanceof Iterable<?> iterable) {
      List<Object> out = new ArrayList<>();
      iterable.forEach(out::add);
      return out;
    }
    if (v != null && v.getClass().isArray())
      return new ArrayList<>(java.util.Arrays.asList((Object[]) v));
    throw error(
        PythonErrorType.TYPE_ERROR,
        "'" + (v == null ? "NoneType" : Py.typeName(v)) + "' object is not iterable");
  }

  private static List<String> chars(String s) {
    List<String> out = new ArrayList<>(s.length());
    s.codePoints().forEach(cp -> out.add(new String(Character.toChars(cp))));
    return out;
  }

  /** '{% for x in e if cond %}' helper: filters the iterable through a bound eval. */
  public static Object forIf(Object iterable, Object cond64, Object varSpec) {
    Iterator<?> it = ((List<?>) pyIter(iterable)).iterator();
    List<Object> keep = new ArrayList<>();
    String[] vars = String.valueOf(varSpec).split(",");
    for (int i = 0; i < vars.length; i++) vars[i] = vars[i].trim();
    JinjavaInterpreter in = JinjavaInterpreter.getCurrent();
    while (it.hasNext()) {
      Object item = it.next();
      if (vars.length == 1) {
        bind(vars[0], item);
      } else {
        Iterator<?> parts = ((List<?>) pyIter(item)).iterator();
        for (String var : vars) bind(var, parts.hasNext() ? parts.next() : null);
      }
      if (truth(eval(new String(Base64.getDecoder().decode(String.valueOf(cond64)))))) keep.add(item);
    }
    return keep;
  }

  private static void bind(String name, Object value) {
    JinjavaInterpreter in = JinjavaInterpreter.getCurrent();
    if (in != null) in.getContext().put(name, value);
  }

  /** Python %-formatting: '%s|%r' % ('a','a'), '%%', %d/%f/%x/%o/%c. */
  static String percent(String fmt, Object arg) {
    Object[] argv;
    if (arg instanceof dev.javacpp.python.PyTuple<?> t) {
      argv = new Object[t.size()];
      for (int i = 0; i < t.size(); i++) argv[i] = t.get(i);
    } else if (arg instanceof List<?> l) {
      argv = l.toArray();
    } else {
      argv = new Object[] {arg};
    }
    StringBuilder out = new StringBuilder(fmt.length() + 16);
    int at = 0;
    for (int i = 0; i < fmt.length(); i++) {
      if (fmt.charAt(i) != '%') {
        out.append(fmt.charAt(i));
        continue;
      }
      if (i + 1 < fmt.length() && fmt.charAt(i + 1) == '%') {
        out.append('%');
        i++;
        continue;
      }
      int j = i + 1;
      while (j < fmt.length() && "-+ #0".indexOf(fmt.charAt(j)) >= 0) j++;
      while (j < fmt.length() && (Character.isDigit(fmt.charAt(j)) || fmt.charAt(j) == '*')) j++;
      if (j < fmt.length() && fmt.charAt(j) == '.') {
        j++;
        while (j < fmt.length() && (Character.isDigit(fmt.charAt(j)) || fmt.charAt(j) == '*')) j++;
      }
      if (j >= fmt.length())
        throw error(PythonErrorType.VALUE_ERROR, "incomplete format");
      char conv = fmt.charAt(j);
      if (at >= argv.length)
        throw error(PythonErrorType.TYPE_ERROR, "not enough arguments for format string");
      Object v = argv[at++];
      out.append(
          switch (conv) {
            case 's' -> dev.javacpp.python.Py.str(v);
            case 'r' -> dev.javacpp.python.Py.repr(v);
            case 'd', 'i', 'u' -> String.valueOf(toBig(v));
            case 'f', 'F' -> String.valueOf(toD(v));
            case 'x' -> Long.toHexString(((Number) unnone(v)).longValue());
            case 'X' -> Long.toHexString(((Number) unnone(v)).longValue()).toUpperCase();
            case 'o' -> Long.toOctalString(((Number) unnone(v)).longValue());
            case 'c' -> v instanceof Number n ? new String(Character.toChars(n.intValue())) : String.valueOf(v);
            case '%' -> "%";
            default -> throw error(
                PythonErrorType.VALUE_ERROR, "unsupported format character '" + conv + "'");
          });
      i = j;
    }
    if (at < argv.length)
      throw error(PythonErrorType.TYPE_ERROR, "not all arguments converted during string formatting");
    return out.toString();
  }

  /** Minimal str.format: '{}', '{0}', '{name}', '{!r}', '{!s}', '{name.attr}', '{0[key]}'. */
  static String format(String fmt, Object[] args, Map<String, Object> kwargs) {
    StringBuilder out = new StringBuilder(fmt.length() + 16);
    int auto = 0;
    for (int i = 0; i < fmt.length(); i++) {
      char c = fmt.charAt(i);
      if (c == '{') {
        if (i + 1 < fmt.length() && fmt.charAt(i + 1) == '{') {
          out.append('{');
          i++;
          continue;
        }
        int end = fmt.indexOf('}', i);
        if (end < 0)
          throw error(PythonErrorType.VALUE_ERROR, "Single '{' encountered in format string");
        String spec = fmt.substring(i + 1, end);
        String conv = null;
        int bang = spec.indexOf('!');
        if (bang >= 0) {
          conv = spec.substring(bang + 1);
          spec = spec.substring(0, bang);
        }
        int colon = spec.indexOf(':');
        if (colon >= 0) spec = spec.substring(0, colon);
        Object value;
        if (spec.isEmpty()) {
          if (auto >= args.length)
            throw error(
                PythonErrorType.INDEX_ERROR, "Replacement index " + auto + " out of range");
          value = args[auto++];
        } else if (spec.matches("\\d+")) {
          int idx = Integer.parseInt(spec);
          if (idx >= args.length)
            throw error(
                PythonErrorType.INDEX_ERROR, "Replacement index " + idx + " out of range");
          value = args[idx];
        } else {
          int dot = spec.indexOf('.'), bracket = spec.indexOf('[');
          String root = spec;
          if (dot >= 0) root = spec.substring(0, Math.min(dot, spec.length()));
          if (bracket >= 0 && (dot < 0 || bracket < dot)) root = spec.substring(0, bracket);
          value =
              spec.matches("\\d+.*")
                  ? args[Integer.parseInt(root)]
                  : kwargs.get(root);
          if (value == null && !kwargs.containsKey(root) && !spec.matches("\\d+.*"))
            throw error(PythonErrorType.KEY_ERROR, root);
          String rest = spec.substring(root.length());
          while (!rest.isEmpty()) {
            if (rest.startsWith(".")) {
              int j = rest.indexOf('[', 1);
              String attr =
                  j < 0 ? rest.substring(1) : rest.substring(1, j);
              value = PythonJinjaTemplate.dictGet(value, attr);
              if (value instanceof PythonJinjaTemplate.PyDeferredError deferred)
                throw deferred.error;
              rest = j < 0 ? "" : rest.substring(j);
            } else if (rest.startsWith("[")) {
              int j = rest.indexOf(']');
              String key = rest.substring(1, j);
              value =
                  PythonJinjaTemplate.index(
                      value, key.matches("\\d+") ? Long.parseLong(key) : stripQuotes(key));
              if (value instanceof PythonJinjaTemplate.PyDeferredError deferred)
                throw deferred.error;
              rest = rest.substring(j + 1);
            }
          }
        }
        out.append(
            "r".equals(conv) ? Py.repr(value) : dev.javacpp.python.Py.str(value));
        i = end;
        continue;
      }
      if (c == '}' && i + 1 < fmt.length() && fmt.charAt(i + 1) == '}') {
        out.append('}');
        i++;
        continue;
      }
      out.append(c);
    }
    return out.toString();
  }

  private static String stripQuotes(String s) {
    if (s.length() >= 2
        && ((s.charAt(0) == '\'' && s.charAt(s.length() - 1) == '\'')
            || (s.charAt(0) == '"' && s.charAt(s.length() - 1) == '"')))
      return s.substring(1, s.length() - 1);
    return s;
  }

  private static class PyComplex {
    final double re, im;

    PyComplex(double re, double im) {
      this.re = re;
      this.im = im;
    }

    @Override
    public String toString() {
      return "("
          + format(re)
          + (im >= 0 ? "+" : "-")
          + format(Math.abs(im))
          + "j)";
    }

    private static String format(double v) {
      return Double.toString(v);
    }
  }
}
