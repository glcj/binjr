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

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Stateless helpers that build IoTDB (tree model) SQL statements and convert values.
 * Kept free of any JavaFX / binjr UI dependency so that it can be unit tested in isolation.
 */
public final class IotdbQueries {
    private static final Pattern SIMPLE_NODE = Pattern.compile("[a-zA-Z_\\u2E80-\\u9FFF][a-zA-Z0-9_\\u2E80-\\u9FFF]*");

    private IotdbQueries() {
    }

    /**
     * Quotes a single path node with back-quotes if it is not a plain identifier.
     *
     * @param node a path node (e.g. a measurement name)
     * @return the node, back-quoted if required.
     */
    public static String quoteNode(String node) {
        if (node.startsWith("`") && node.endsWith("`") && node.length() > 1) {
            return node;
        }
        if (SIMPLE_NODE.matcher(node).matches()) {
            return node;
        }
        return "`" + node.replace("`", "``") + "`";
    }

    /**
     * Splits a full IoTDB path into nodes, honouring back-quoted nodes that may contain dots.
     *
     * @param path a full path such as {@code root.sg.`d.1`.s1}
     * @return the list of nodes (quotes preserved).
     */
    public static List<String> splitPath(String path) {
        var nodes = new ArrayList<String>();
        var current = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '`') {
                if (inQuotes && i + 1 < path.length() && path.charAt(i + 1) == '`') {
                    current.append("``");
                    i++;
                    continue;
                }
                inQuotes = !inQuotes;
                current.append(c);
            } else if (c == '.' && !inQuotes) {
                nodes.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        nodes.add(current.toString());
        return nodes;
    }

    /**
     * Returns the last node of a path, stripped of back-quotes.
     */
    public static String lastNode(String path) {
        var nodes = splitPath(path);
        return unquote(nodes.getLast());
    }

    /**
     * Returns the parent of a path (everything but the last node).
     */
    public static String parentPath(String path) {
        var nodes = splitPath(path);
        return String.join(".", nodes.subList(0, nodes.size() - 1));
    }

    public static String unquote(String node) {
        if (node.length() > 1 && node.startsWith("`") && node.endsWith("`")) {
            return node.substring(1, node.length() - 1).replace("``", "`");
        }
        return node;
    }

    public static String showDatabases() {
        return "SHOW DATABASES";
    }

    public static String showChildPaths(String path) {
        return "SHOW CHILD PATHS " + path;
    }

    public static String showTimeseries(String path) {
        return "SHOW TIMESERIES " + path;
    }

    /**
     * Builds a raw data query.
     */
    public static String selectRaw(String device, List<String> measurements, long begin, long end) {
        return "SELECT " + joinMeasurements(measurements) +
                " FROM " + device +
                " WHERE time >= " + begin + " AND time < " + end;
    }

    /**
     * Builds a COUNT query used to decide whether server side aggregation is required.
     */
    public static String selectCount(String device, List<String> measurements, long begin, long end) {
        return "SELECT " + measurements.stream().map(m -> "count(" + quoteNode(m) + ")").collect(Collectors.joining(", ")) +
                " FROM " + device +
                " WHERE time >= " + begin + " AND time < " + end;
    }

    /**
     * Builds a down-sampled query using {@code GROUP BY} time windows.
     *
     * @param functions one aggregation function per measurement (e.g. avg, last_value)
     */
    public static String selectAggregated(String device, List<String> measurements, List<String> functions,
                                          long begin, long end, long bucket) {
        var select = new ArrayList<String>();
        for (int i = 0; i < measurements.size(); i++) {
            select.add(functions.get(i) + "(" + quoteNode(measurements.get(i)) + ")");
        }
        return "SELECT " + String.join(", ", select) +
                " FROM " + device +
                " GROUP BY ([" + begin + ", " + end + "), " + bucket + "ms)";
    }

    /**
     * Query returning the min and max timestamps of a set of series.
     */
    public static String selectTimeBounds(String device, List<String> measurements) {
        return "SELECT " + measurements.stream()
                .map(m -> "min_time(" + quoteNode(m) + "), max_time(" + quoteNode(m) + ")")
                .collect(Collectors.joining(", ")) +
                " FROM " + device;
    }

    /**
     * Computes the GROUP BY window (in ms) so that at most {@code maxPoints} buckets cover the interval.
     */
    public static long bucketSizeMs(long beginMs, long endMs, int maxPoints) {
        long span = Math.max(1, endMs - beginMs);
        return Math.max(1, (long) Math.ceil((double) span / Math.max(1, maxPoints)));
    }

    /**
     * Converts an IoTDB string value into a double; booleans map to 0/1, unparseable values to NaN.
     */
    public static double toDouble(String value) {
        if (value == null || value.isEmpty() || "null".equalsIgnoreCase(value)) {
            return Double.NaN;
        }
        if ("true".equalsIgnoreCase(value)) {
            return 1.0;
        }
        if ("false".equalsIgnoreCase(value)) {
            return 0.0;
        }
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    /**
     * @return true if the IoTDB data type can be plotted.
     */
    public static boolean isPlottable(String dataType) {
        if (dataType == null) {
            return false;
        }
        return switch (dataType.toUpperCase(Locale.ROOT)) {
            case "INT32", "INT64", "FLOAT", "DOUBLE", "BOOLEAN", "TIMESTAMP" -> true;
            default -> false;
        };
    }

    /**
     * @return the aggregation function used to down-sample a series of the given type.
     */
    public static String aggregationFunction(String dataType) {
        return dataType != null && dataType.equalsIgnoreCase("BOOLEAN") ? "last_value" : "avg";
    }

    /**
     * Parses a comma separated list of filters (e.g. "root.sg1, root.sg2").
     */
    public static List<String> parseList(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split("[,;\\s]+")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    public static Instant toInstant(long timestamp, TimestampPrecision precision) {
        return precision.toInstant(timestamp);
    }

    private static String joinMeasurements(List<String> measurements) {
        return measurements.stream().map(IotdbQueries::quoteNode).collect(Collectors.joining(", "));
    }
}
