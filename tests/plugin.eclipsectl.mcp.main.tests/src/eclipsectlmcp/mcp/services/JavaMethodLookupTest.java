package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;

public class JavaMethodLookupTest
{
    @Test
    public void blankSignatureSelectsAnyOverloadAndParenthesesSelectNoParameters() {
        assertNull(JavaMethodLookup.parseParameterTypes(null));
        assertNull(JavaMethodLookup.parseParameterTypes(""));
        assertNull(JavaMethodLookup.parseParameterTypes("  "));
        assertEquals(List.of(), JavaMethodLookup.parseParameterTypes("()"));
        assertEquals(List.of(), JavaMethodLookup.parseParameterTypes(" ( ) "));
    }

    @Test
    public void parameterTypesAreSplitOutsideGenericArguments() {
        assertEquals(List.of("String", "int"), JavaMethodLookup.parseParameterTypes("String, int"));
        assertEquals(List.of("String", "int"), JavaMethodLookup.parseParameterTypes("(String,int)"));
        assertEquals(List.of("Map<String, List<Integer>>", "long"),
                JavaMethodLookup.parseParameterTypes("Map<String, List<Integer>>, long"));
    }

    @Test
    public void typesAreComparedByErasureWithoutParameterNames() {
        assertEquals("Map", JavaMethodLookup.normalize("Map<String, List<Integer>>"));
        assertEquals("java.util.List", JavaMethodLookup.normalize("java.util.List<? extends Number>"));
        assertEquals("String", JavaMethodLookup.normalize("String name"));
        assertEquals("int[]", JavaMethodLookup.normalize("int[] values"));
        assertEquals("String[]", JavaMethodLookup.normalize("String... args"));
        assertEquals("java.util.Map.Entry", JavaMethodLookup.normalize("java.util.Map$Entry"));
    }
}
