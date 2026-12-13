package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.formatter.DefaultCodeFormatterConstants;
import org.junit.jupiter.api.Test;

/** Exact merge results of {@link JavaMemberMerger}: signatures, overloads, fields, nested types and layout. */
public class JavaMemberMergerTest
{
    private static Map<String, String> options()
    {
        Map<String, String> options = JavaCore.getOptions();
        JavaCore.setComplianceOptions(JavaCore.latestSupportedJavaVersion(), options);
        options.put(DefaultCodeFormatterConstants.FORMATTER_TAB_CHAR, JavaCore.TAB);
        return options;
    }

    private static JavaMemberMerger.Result merge(String source, String className, String newSource)
    {
        return JavaMemberMerger.merge(source, className, newSource, options(), "Test.java");
    }

    private static String lines(String... lines)
    {
        return String.join("\n", lines) + "\n";
    }

    @Test
    void qualifiedParameterMatchesImportedSimpleName()
    {
        String source = lines("import java.util.Map;", "", "class A {", "    void put(Map<String, String> m) {", "    }", "",
                "    void put(java.awt.List l) {", "    }", "}");
        JavaMemberMerger.Result result = merge(source, null, "void put(java.util.Map<Integer, Integer> m) {\n}");
        assertEquals(lines("import java.util.Map;", "", "class A {", "    void put(java.util.Map<Integer, Integer> m) {",
                "    }", "", "    void put(java.awt.List l) {", "    }", "}"), result.source());
        assertEquals(List.of("Replaced method 'put(java.util.Map<Integer,Integer>)'"), result.actions());
    }

    @Test
    void sameSimpleNameInAnotherPackageIsAnOverload()
    {
        String source = lines("class A {", "    void put(java.awt.List l) {", "    }", "}");
        JavaMemberMerger.Result result = merge(source, null, "void put(java.util.List<String> l) {\n}");
        assertEquals(lines("class A {", "    void put(java.awt.List l) {", "    }", "",
                "    void put(java.util.List<String> l) {", "    }", "}"), result.source());
    }

    @Test
    void constructorOverloadsAreDistinguished()
    {
        String source = lines("public class Store {", "    public Store(int v) {", "    }", "}");
        String added = merge(source, null, "public Store(String v) {\n}").source();
        assertEquals(lines("public class Store {", "    public Store(int v) {", "    }", "", "    public Store(String v) {",
                "    }", "}"), added);
        JavaMemberMerger.Result replaced = merge(source, null, "public Store(int count) {\n    this();\n}");
        assertEquals(lines("public class Store {", "    public Store(int count) {", "        this();", "    }", "}"),
                replaced.source());
        assertEquals(List.of("Replaced constructor 'Store(int)'"), replaced.actions());
    }

    @Test
    void misnamedConstructorIsRefused()
    {
        String source = lines("public class Store {", "}");
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> merge(source, null, "void ok() {\n}\nother(int v) {\n}"));
        assertTrue(error.getMessage().contains("No changes were written"), error.getMessage());
    }

    @Test
    void duplicateSignaturesInNewSourceAreRefused()
    {
        String source = lines("class A {", "}");
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> merge(source, null, "void f(java.util.List<String> a) {\n}\nvoid f(java.util.List<Integer> b) {\n}"));
        assertTrue(error.getMessage().contains("more than once"), error.getMessage());
    }

    @Test
    void fieldMovedFromTwoDeclarationsIntoOne()
    {
        String source = lines("class A {", "    private int a = 1, b = 2;", "", "    private String name;", "}");
        JavaMemberMerger.Result result = merge(source, null, "private int a, name;");
        assertEquals(lines("class A {", "    private int b = 2;", "    private int a, name;", "}"), result.source());
        assertEquals(List.of("Replaced field 'a, name'"), result.actions());
    }

    @Test
    void unchangedMembersProduceNoEdit()
    {
        String source = lines("class A {", "    int x; // count", "", "    void f() {", "    }", "}");
        JavaMemberMerger.Result result = merge(source, null, "int x; // count\nvoid f() {\n}");
        assertEquals(source, result.source());
        assertEquals(List.of("Unchanged field 'x'", "Unchanged method 'f()'"), result.actions());
    }

    @Test
    void enumMethodGetsTheMissingSemicolon()
    {
        String source = lines("public enum Color {", "    RED, GREEN", "}");
        String merged = merge(source, null, "public String lower() {\n    return name().toLowerCase();\n}").source();
        assertEquals(lines("public enum Color {", "    RED, GREEN;", "", "    public String lower() {",
                "        return name().toLowerCase();", "    }", "}"), merged);
    }

    @Test
    void interfaceMembersParseInAnInterfaceContext()
    {
        String source = lines("public interface Api {", "    void a();", "}");
        assertEquals(lines("public interface Api {", "    void a();", "", "    void b(int x);", "}"),
                merge(source, null, "void b(int x);").source());
    }

    @Test
    void recordCompactConstructorIsAddedToAnEmptyBody()
    {
        String source = lines("public record Point(int x, int y) {", "}");
        assertEquals(lines("public record Point(int x, int y) {", "\tpublic Point {", "\t\tif (x < 0)",
                "\t\t\tthrow new IllegalArgumentException();", "\t}", "}"),
                merge(source, null, "public Point {\n\tif (x < 0)\n\t\tthrow new IllegalArgumentException();\n}")
                        .source());
    }

    @Test
    void emptySingleLineBodyGetsItsOwnLines()
    {
        String source = lines("public class Empty {}");
        assertEquals(lines("public class Empty {", "\tvoid m() {", "\t}", "}"),
                merge(source, null, "void m() {\n}").source());
    }

    @Test
    void lineDelimitersOfTheFileArePreserved()
    {
        String source = "class A {\r\n    void a() {\r\n    }\r\n}\r\n";
        assertEquals("class A {\r\n    void a() {\r\n    }\r\n\r\n    void b() {\r\n        b();\r\n    }\r\n}\r\n",
                merge(source, null, "void b() {\n    b();\n}").source());
    }

    @Test
    void nestedTypeIsFoundByQualifiedName()
    {
        String source = lines("package p;", "", "class Outer {", "    class Inner {", "        void f(int a) {", "        }",
                "    }", "}");
        JavaMemberMerger.Result result = merge(source, "p.Outer.Inner", "void f(long a) {\n}");
        assertEquals(lines("package p;", "", "class Outer {", "    class Inner {", "        void f(int a) {", "        }", "",
                "        void f(long a) {", "        }", "    }", "}"), result.source());
        assertEquals("p.Outer.Inner", result.typeName());
    }

    @Test
    void initializerBlocksAreRefused()
    {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> merge(lines("class A {", "}"), null, "static {\n}"));
        assertTrue(error.getMessage().contains("initializer block"), error.getMessage());
    }

    @Test
    void unbalancedBracesAreRefused()
    {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> merge(lines("class A {", "}"), null, "void f() {\n}\n}\nclass B {"));
        assertTrue(error.getMessage().contains("No changes were written"), error.getMessage());
    }
}
