package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.eclipse.jdt.core.JavaCore;
import org.junit.jupiter.api.Test;

/** Member selection (names, signatures, overloads) and exact results of {@link JavaMemberRemover}. */
public class JavaMemberRemoverTest
{
    private static Map<String, String> options()
    {
        Map<String, String> options = JavaCore.getOptions();
        JavaCore.setComplianceOptions(JavaCore.latestSupportedJavaVersion(), options);
        return options;
    }

    private static JavaMemberRemover.Result remove(String source, String className, String members)
    {
        return JavaMemberRemover.remove(source, className, members, options(), "Store.java");
    }

    private static String removed(String source, String members)
    {
        return remove(source, null, members).source();
    }

    private static String refused(String source, String members)
    {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> remove(source, null, members));
        assertTrue(error.getMessage().contains("No changes were written") || error.getMessage().contains("not find"),
                error.getMessage());
        return error.getMessage();
    }

    private static String lines(String... lines)
    {
        return String.join("\n", lines) + "\n";
    }

    private static final String STORE = lines("package com.example;", "", "public class Store {", "    private int value;",
            "", "    public Store(int value) {", "        this.value = value;", "    }", "", "    /** Saves an int. */",
            "    public void save(int v) {", "    }", "", "    public void save(String v) {", "    }", "",
            "    public int value() {", "        return value;", "    }", "}");

    @Test
    void overloadedNameIsRefused()
    {
        String message = refused(STORE, "save");
        assertTrue(message.contains("'save' is overloaded"), message);
        assertTrue(message.contains("save(int) (line 11)"), message);
        assertTrue(message.contains("save(String) (line 14)"), message);
    }

    @Test
    void signatureSelectsOneOverload()
    {
        JavaMemberRemover.Result result = remove(STORE, null, "save(String)");
        assertEquals(lines("package com.example;", "", "public class Store {", "    private int value;", "",
                "    public Store(int value) {", "        this.value = value;", "    }", "", "    /** Saves an int. */",
                "    public void save(int v) {", "    }", "", "    public int value() {", "        return value;", "    }",
                "}"), result.source());
        assertEquals("com.example.Store", result.typeName());
        assertEquals(List.of("Removed method 'save(String)'"), result.actions());
    }

    @Test
    void javadocIsRemovedWithItsMember()
    {
        assertEquals(lines("package com.example;", "", "public class Store {", "    private int value;", "",
                "    public Store(int value) {", "        this.value = value;", "    }", "", "    public void save(String v) {",
                "    }", "", "    public int value() {", "        return value;", "    }", "}"),
                removed(STORE, "save(int)"));
    }

    @Test
    void qualifiedOrNamedParametersMatch()
    {
        String expected = removed(STORE, "save(String)");
        assertEquals(expected, removed(STORE, "save(java.lang.String)"));
        assertEquals(expected, removed(STORE, "save(String v)"));
        assertEquals(expected, removed(STORE, "save( String )"));
    }

    @Test
    void unknownSignatureListsTheDeclarationsWithThatName()
    {
        String message = refused(STORE, "save(long)");
        assertTrue(message.contains("Method 'save(long)' not found in Store"), message);
        assertTrue(message.contains("save(int) (line 11), save(String) (line 14)"), message);
    }

    @Test
    void plainNameSelectsTheFieldAndEmptyParenthesesTheMethod()
    {
        JavaMemberRemover.Result field = remove(STORE, null, "value");
        assertEquals(List.of("Removed field 'value'"), field.actions());
        assertTrue(field.source().startsWith(lines("package com.example;", "", "public class Store {", "",
                "    public Store(int value) {")), field.source());

        JavaMemberRemover.Result method = remove(STORE, null, "value()");
        assertEquals(List.of("Removed method 'value()'"), method.actions());
        assertTrue(method.source().endsWith(lines("    public void save(String v) {", "    }", "}")), method.source());
        assertTrue(method.source().contains("private int value;"));
    }

    @Test
    void constructorIsSelectedBySignatureOrUniqueName()
    {
        String expected = lines("package com.example;", "", "public class Store {", "    private int value;", "",
                "    /** Saves an int. */", "    public void save(int v) {", "    }", "", "    public void save(String v) {",
                "    }", "", "    public int value() {", "        return value;", "    }", "}");
        assertEquals(expected, removed(STORE, "Store(int)"));
        assertEquals(List.of("Removed constructor 'Store(int)'"), remove(STORE, null, "Store").actions());
    }

    @Test
    void severalMembersAreRemovedFromOneParse()
    {
        String source = lines("public class CleanClass {", "", "    private int value;", "",
                "    public int getValue() {", "        return value;", "    }", "", "    public void setValue(int value) {",
                "        this.value = value;", "    }", "", "    public String toString() {", "        return \"\";",
                "    }", "}");
        JavaMemberRemover.Result result = remove(source, null, "getValue, setValue");
        assertEquals(lines("public class CleanClass {", "", "    private int value;", "",
                "    public String toString() {", "        return \"\";", "    }", "}"), result.source());
        assertEquals(List.of("Removed method 'getValue()'", "Removed method 'setValue(int)'"), result.actions());
        // Adjacent members whose lines end with trailing whitespace share it: removals are merged, never overlap.
        String trailing = source.replace("    }\n", "    }  \n");
        assertEquals(lines("public class CleanClass {", "", "    public String toString() {", "        return \"\";",
                "    }  ", "}"), removed(trailing, "getValue,setValue,value"));
    }

    @Test
    void signaturesWithSeveralParametersAreSplitCorrectly()
    {
        String source = lines("import java.util.Map;", "class A {", "    int x;", "    void put(Map<String, Integer> m, int i) {",
                "    }", "    void put(Map<String, Integer> m) {", "    }", "}");
        JavaMemberRemover.Result result = remove(source, null, "put(Map<String, Integer>, int), x");
        assertEquals(lines("import java.util.Map;", "class A {", "    void put(Map<String, Integer> m) {", "    }", "}"),
                result.source());
        assertEquals(List.of("Removed method 'put(Map<String,Integer>, int)'", "Removed field 'x'"), result.actions());
    }

    @Test
    void duplicatesAreRemovedOnce()
    {
        JavaMemberRemover.Result result = remove(STORE, null, "value(),value(), save(int),save(int v)");
        assertEquals(List.of("Removed method 'value()'", "Removed method 'save(int)'"), result.actions());
    }

    @Test
    void someVariablesOfAFieldDeclarationAreKept()
    {
        String source = lines("class A {", "    private int a = 1, b, c; // abc", "    void m() {", "    }", "}");
        assertEquals(lines("class A {", "    private int a = 1, c; // abc", "    void m() {", "    }", "}"),
                removed(source, "b"));
        assertEquals(lines("class A {", "    private int b; // abc", "    void m() {", "    }", "}"),
                removed(source, "a,c"));
        assertEquals(lines("class A {", "    void m() {", "    }", "}"), removed(source, "a, b, c,b"));
    }

    @Test
    void genericMethodMatchesItsTypeVariableOrItsErasure()
    {
        String source = lines("class A<E extends Number> {", "    <T> void put(T t) {", "    }", "", "    void put(String s) {",
                "    }", "", "    void add(E e) {", "    }", "}");
        String expected = lines("class A<E extends Number> {", "", "    void put(String s) {", "    }", "", "    void add(E e) {",
                "    }", "}");
        assertEquals(expected, removed(source, "put(T)"));
        assertEquals(expected, removed(source, "put(Object)"));
        assertEquals(removed(source, "add(E)"), removed(source, "add(Number)"));
        assertTrue(refused(source, "put").contains("overloaded"));
    }

    @Test
    void memberTypesAndNestedTargetsAreSupported()
    {
        String source = lines("class Outer {", "    static class Inner {", "        int a;", "        int b;", "    }", "",
                "    interface Callback {", "    }", "}");
        assertEquals(lines("class Outer {", "    static class Inner {", "        int a;", "        int b;", "    }", "}"),
                removed(source, "Callback"));
        JavaMemberRemover.Result result = remove(source, "Outer.Inner", "a");
        assertEquals(lines("class Outer {", "    static class Inner {", "        int b;", "    }", "", "    interface Callback {",
                "    }", "}"), result.source());
        assertEquals("Outer.Inner", result.typeName());
    }

    @Test
    void anyUnknownMemberRefusesTheWholeRemoval()
    {
        String message = refused(STORE, "save(int),missing");
        assertTrue(message.contains("Member 'missing' not found in Store"), message);
        assertTrue(refused(STORE, "save(int").contains("Invalid method signature"));
        assertTrue(refused(STORE, "save(int>)").contains("Invalid method signature"));
        assertTrue(refused(STORE, "a.b").contains("Invalid member"));
        assertTrue(refused(STORE, " , ").contains("members cannot be empty"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> remove(STORE, "Missing", "value")).getMessage()
                .contains("Could not find class 'Missing'"));
    }

    @Test
    void crlfDelimitersArePreserved()
    {
        String source = STORE.replace("\n", "\r\n");
        assertEquals(removed(STORE, "save(String),value").replace("\n", "\r\n"), removed(source, "save(String),value"));
    }

    @Test
    void sourceWithoutFinalNewlineKeepsNone()
    {
        String source = "class A {\n    int a;\n    int b;\n}";
        assertEquals("class A {\n    int a;\n}", removed(source, "b"));
    }
}
