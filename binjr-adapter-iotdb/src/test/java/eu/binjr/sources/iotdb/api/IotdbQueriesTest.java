/*
 *    Copyright 2026 Frederic Thevenet
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package eu.binjr.sources.iotdb.api;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class IotdbQueriesTest {

    @Test
    void quoteNode() {
        assertEquals("s1", IotdbQueries.quoteNode("s1"));
        assertEquals("`1abc`", IotdbQueries.quoteNode("1abc"));
        assertEquals("`a.b`", IotdbQueries.quoteNode("a.b"));
        assertEquals("`a``b`", IotdbQueries.quoteNode("a`b"));
        assertEquals("`x y`", IotdbQueries.quoteNode("`x y`"));
    }

    @Test
    void splitPathHonoursBackQuotes() {
        assertEquals(List.of("root", "sg", "`d.1`", "s1"), IotdbQueries.splitPath("root.sg.`d.1`.s1"));
        assertEquals("d.1", IotdbQueries.lastNode("root.sg.`d.1`"));
        assertEquals("root.sg.`d.1`", IotdbQueries.parentPath("root.sg.`d.1`.s1"));
    }

    @Test
    void rawQuery() {
        assertEquals("SELECT s1, `2x` FROM root.sg.d1 WHERE time >= 10 AND time < 20",
                IotdbQueries.selectRaw("root.sg.d1", List.of("s1", "2x"), 10, 20));
    }

    @Test
    void aggregatedQuery() {
        assertEquals("SELECT avg(s1), last_value(b) FROM root.sg.d1 GROUP BY ([0, 1000), 10ms)",
                IotdbQueries.selectAggregated("root.sg.d1", List.of("s1", "b"), List.of("avg", "last_value"), 0, 1000, 10));
    }

    @Test
    void bucketSize() {
        assertEquals(10, IotdbQueries.bucketSizeMs(0, 1000, 100));
        assertEquals(11, IotdbQueries.bucketSizeMs(0, 1001, 100));
        assertEquals(1, IotdbQueries.bucketSizeMs(0, 5, 100));
    }

    @Test
    void valueConversion() {
        assertEquals(1.0, IotdbQueries.toDouble("true"));
        assertEquals(0.0, IotdbQueries.toDouble("false"));
        assertEquals(3.5, IotdbQueries.toDouble("3.5"));
        assertTrue(Double.isNaN(IotdbQueries.toDouble("null")));
        assertTrue(Double.isNaN(IotdbQueries.toDouble("abc")));
    }

    @Test
    void typesAndAggregation() {
        assertTrue(IotdbQueries.isPlottable("DOUBLE"));
        assertTrue(IotdbQueries.isPlottable("boolean"));
        assertFalse(IotdbQueries.isPlottable("TEXT"));
        assertFalse(IotdbQueries.isPlottable("BLOB"));
        assertEquals("avg", IotdbQueries.aggregationFunction("INT32"));
        assertEquals("last_value", IotdbQueries.aggregationFunction("BOOLEAN"));
    }

    @Test
    void parseList() {
        assertEquals(List.of("root.a", "root.b"), IotdbQueries.parseList(" root.a, root.b ;"));
        assertEquals(List.of(), IotdbQueries.parseList("  "));
    }

    @Test
    void precisionRoundTrip() {
        var t = Instant.parse("2026-01-02T03:04:05.123456789Z");
        assertEquals(t.toEpochMilli(), TimestampPrecision.MS.fromInstant(t));
        assertEquals(Instant.parse("2026-01-02T03:04:05.123456Z"), TimestampPrecision.US.toInstant(TimestampPrecision.US.fromInstant(t)));
        assertEquals(t, TimestampPrecision.NS.toInstant(TimestampPrecision.NS.fromInstant(t)));
    }
}
