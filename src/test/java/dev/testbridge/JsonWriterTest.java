package dev.testbridge;

import org.junit.jupiter.api.Test;

import dev.testbridge.internal.JsonWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JsonWriterTest
{
    @Test
    void writesAnEmptyObject()
    {
        assertEquals("{}", JsonWriter.document(state ->
        {
        }));
    }

    @Test
    void separatesMembersAndKeepsNestingIndependent()
    {
        String json = JsonWriter
            .document(state -> state.put("a", 1L).object("b", inner -> inner.put("c", true).put("d", "x")).array("e", array -> array.add(1L).object(item -> item.put("f", "g"))).put("h", 2L));
        assertEquals("{\"a\":1,\"b\":{\"c\":true,\"d\":\"x\"},\"e\":[1,{\"f\":\"g\"}],\"h\":2}", json);
    }

    @Test
    void escapesWhatJsonAndJavaScriptBothNeed()
    {
        String json = JsonWriter.document(state -> state.put("k", "a\"b\\c\nd\te\u0001f\u2028g"));
        assertEquals("{\"k\":\"a\\\"b\\\\c\\nd\\te\\u0001f\\u2028g\"}", json);
    }

    @Test
    void writesNullForAbsentStrings()
    {
        assertEquals("{\"k\":null}", JsonWriter.document(state -> state.put("k", (String) null)));
    }

    /**
     * The case that matters for rendering checks: a fog value that came out as NaN must still
     * produce a parseable document, and must not be mistaken for a number.
     */
    @Test
    void writesNullForNaNAndInfinity()
    {
        String json = JsonWriter.document(state -> state.put("nan", Double.NaN).put("inf", Double.POSITIVE_INFINITY).put("negativeInf", Double.NEGATIVE_INFINITY));
        assertEquals("{\"nan\":null,\"inf\":null,\"negativeInf\":null}", json);
    }

    @Test
    void writesWholeDoublesWithoutATrailingZero()
    {
        assertEquals("{\"a\":64,\"b\":1.5}", JsonWriter.document(state -> state.put("a", 64.0).put("b", 1.5)));
    }

    @Test
    void writesVectorsAsThreeNumbers()
    {
        assertEquals("{\"position\":[1,2.5,-3]}", JsonWriter.document(state -> state.putVector("position", 1.0, 2.5, -3.0)));
    }
}
