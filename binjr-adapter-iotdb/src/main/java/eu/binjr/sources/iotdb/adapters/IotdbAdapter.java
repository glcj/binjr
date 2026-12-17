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

package eu.binjr.sources.iotdb.adapters;

import eu.binjr.common.javafx.controls.TimeRange;
import eu.binjr.common.logging.Logger;
import eu.binjr.common.preferences.ObfuscatedString;
import eu.binjr.core.data.adapters.BaseDataAdapter;
import eu.binjr.core.data.adapters.SourceBinding;
import eu.binjr.core.data.adapters.TimeSeriesBinding;
import eu.binjr.core.data.exceptions.DataAdapterException;
import eu.binjr.core.data.exceptions.FetchingDataFromAdapterException;
import eu.binjr.core.data.exceptions.InvalidAdapterParameterException;
import eu.binjr.core.data.timeseries.DoubleTimeSeriesProcessor;
import eu.binjr.core.data.timeseries.TimeSeriesProcessor;
import eu.binjr.core.data.workspace.TimeSeriesInfo;
import eu.binjr.core.preferences.UserPreferences;
import eu.binjr.sources.iotdb.api.IotdbQueries;
import eu.binjr.sources.iotdb.api.TimestampPrecision;
import javafx.scene.chart.XYChart;
import javafx.scene.control.TreeItem;
import org.apache.iotdb.isession.pool.SessionDataSetWrapper;
import org.apache.iotdb.session.pool.SessionPool;
import org.apache.tsfile.read.common.Field;
import org.apache.tsfile.read.common.RowRecord;
import org.eclipse.fx.ui.controls.tree.FilterableTreeItem;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * A {@link eu.binjr.core.data.adapters.DataAdapter} that reads time series from an Apache IoTDB server or cluster
 * (tree model, {@code root.*}) through the native Java Session API.
 * <p>
 * The binding tree mirrors the IoTDB path hierarchy: database, intermediate nodes / devices, then measurements.
 * Leaf bindings use the device path as their path and the measurement name as their label, so all series
 * of a device dropped on a chart are fetched with a single query.
 */
public class IotdbAdapter extends BaseDataAdapter<Double> {
    private static final Logger logger = Logger.create(IotdbAdapter.class);
    static final String NODE_URLS = "nodeUrls";
    static final String USER = "user";
    static final String PASSWORD = "password";
    static final String ZONE_ID = "zoneId";
    static final String USE_SSL = "useSsl";
    static final String TRUST_STORE = "trustStore";
    static final String TRUST_STORE_PWD = "trustStorePwd";
    static final String DATABASES = "databases";

    private final UserPreferences userPrefs = UserPreferences.getInstance();
    private final IotdbAdapterPreferences adapterPrefs = (IotdbAdapterPreferences) getAdapterInfo().getPreferences();
    private final Map<String, String> dataTypes = new ConcurrentHashMap<>();

    private List<String> nodeUrls = List.of();
    private String user;
    private ObfuscatedString password;
    private ZoneId zoneId = ZoneId.systemDefault();
    private boolean useSsl = false;
    private String trustStore;
    private ObfuscatedString trustStorePwd;
    private List<String> databaseFilter = List.of();
    private volatile SessionPool sessionPool;

    /**
     * Initializes a new instance of the {@link IotdbAdapter} class (used when restoring a workspace).
     */
    public IotdbAdapter() {
        super();
    }

    /**
     * Initializes a new instance of the {@link IotdbAdapter} class.
     *
     * @param nodeUrls       one or more "host:port" IoTDB node addresses
     * @param user           user name
     * @param password       password (may be null)
     * @param zoneId         time zone used to display timestamps
     * @param useSsl         true to connect using SSL/TLS
     * @param trustStore     path to a trust store (may be null)
     * @param trustStorePwd  trust store password (may be null)
     * @param databaseFilter databases to display; empty to show them all
     */
    public IotdbAdapter(List<String> nodeUrls,
                        String user,
                        ObfuscatedString password,
                        ZoneId zoneId,
                        boolean useSsl,
                        String trustStore,
                        ObfuscatedString trustStorePwd,
                        List<String> databaseFilter) {
        super();
        this.nodeUrls = List.copyOf(nodeUrls);
        this.user = user;
        this.password = password;
        this.zoneId = zoneId;
        this.useSsl = useSsl;
        this.trustStore = trustStore;
        this.trustStorePwd = trustStorePwd;
        this.databaseFilter = List.copyOf(databaseFilter);
    }

    // region Binding tree

    @Override
    public FilterableTreeItem<SourceBinding> getBindingTree() throws DataAdapterException {
        var tree = new FilterableTreeItem<SourceBinding>(
                new TimeSeriesBinding.Builder()
                        .withAdapter(this)
                        .withLabel(getSourceName())
                        .withPath("root")
                        .build());
        var databases = new ArrayList<String>();
        query(IotdbQueries.showDatabases(), r -> databases.add(r.get("Database")));
        databases.stream()
                .filter(this::isDatabaseSelected)
                .sorted()
                .forEach(db -> tree.getInternalChildren().add(makeBranch(db, db, tree.getValue())));
        return tree;
    }

    private boolean isDatabaseSelected(String db) {
        return databaseFilter.isEmpty() || databaseFilter.stream().anyMatch(f -> f.equalsIgnoreCase(db));
    }

    private LazyTreeItem makeBranch(String path, String label, SourceBinding parent) {
        return new LazyTreeItem(new TimeSeriesBinding.Builder()
                .withAdapter(this)
                .withLabel(label)
                .withPath(path)
                .withParent(parent)
                .build(),
                this::loadChildren);
    }

    /**
     * Loads the direct children of a node: measurements become leaves, other nodes lazy branches.
     */
    List<TreeItem<SourceBinding>> loadChildren(LazyTreeItem parentItem) throws DataAdapterException {
        var parent = parentItem.getValue();
        String path = parent.getPath();
        var measurements = new TreeMap<String, String>(); // full path -> data type
        query(IotdbQueries.showTimeseries(path + ".*"), r -> measurements.put(r.get("Timeseries"), r.get("DataType")));
        measurements.forEach(dataTypes::put);
        var branches = new TreeSet<String>();
        query(IotdbQueries.showChildPaths(path), r -> {
            var child = r.get("ChildPaths");
            if (child != null && !measurements.containsKey(child)) {
                branches.add(child);
            }
        });
        var children = new ArrayList<TreeItem<SourceBinding>>();
        for (var child : branches) {
            children.add(makeBranch(child, IotdbQueries.lastNode(child), parent));
        }
        measurements.forEach((fullPath, type) -> {
            if (IotdbQueries.isPlottable(type)) {
                children.add(new TreeItem<>(new TimeSeriesBinding.Builder()
                        .withAdapter(this)
                        .withLabel(IotdbQueries.lastNode(fullPath))
                        .withLegend(fullPath)
                        .withPath(path)
                        .withParent(parent)
                        .build()));
            } else {
                logger.debug(() -> "Skipping non numeric series " + fullPath + " (" + type + ")");
            }
        });
        return children;
    }

    // endregion

    // region Data

    @Override
    public Map<TimeSeriesInfo<Double>, TimeSeriesProcessor<Double>> fetchData(String path,
                                                                               Instant begin,
                                                                               Instant end,
                                                                               List<TimeSeriesInfo<Double>> seriesInfo,
                                                                               boolean bypassCache) throws DataAdapterException {
        ensureNotClosed();
        Map<TimeSeriesInfo<Double>, TimeSeriesProcessor<Double>> result = new HashMap<>();
        if (seriesInfo.isEmpty()) {
            return result;
        }
        var measurements = seriesInfo.stream().map(s -> s.getBinding().getLabel()).toList();
        seriesInfo.forEach(s -> result.put(s, new DoubleTimeSeriesProcessor()));
        var precision = adapterPrefs.timestampPrecision.get();
        long b = precision.fromInstant(begin);
        long e = precision.fromInstant(end);
        int maxSamples = adapterPrefs.maxSamplesAllowed.get().intValue();

        String sql;
        if (!adapterPrefs.disableServerSideDownsampling.get() && maxSamples > 0 &&
                countMax(path, measurements, b, e) > maxSamples) {
            resolveDataTypes(path, measurements);
            var functions = measurements.stream()
                    .map(m -> IotdbQueries.aggregationFunction(dataTypes.get(path + "." + IotdbQueries.quoteNode(m))))
                    .toList();
            long bucketMs = IotdbQueries.bucketSizeMs(begin.toEpochMilli(), end.toEpochMilli(), maxSamples);
            sql = IotdbQueries.selectAggregated(path, measurements, functions, b, e, bucketMs);
        } else {
            sql = IotdbQueries.selectRaw(path, measurements, b, e);
        }
        int[] rows = {0};
        query(sql, r -> {
            var ts = ZonedDateTime.ofInstant(precision.toInstant(r.record().getTimestamp()), zoneId);
            var fields = r.record().getFields();
            for (int i = 0; i < seriesInfo.size() && i < fields.size(); i++) {
                double v = toDouble(fields.get(i));
                if (!Double.isNaN(v)) {
                    result.get(seriesInfo.get(i)).addSample(new XYChart.Data<>(ts, v));
                }
            }
            rows[0]++;
        });
        logger.trace(() -> "Fetched " + rows[0] + " rows from " + path + " with: " + sql);
        return result;
    }

    @Override
    public TimeRange getInitialTimeRange(String path, List<TimeSeriesInfo<Double>> seriesInfo) throws DataAdapterException {
        ensureNotClosed();
        var precision = adapterPrefs.timestampPrecision.get();
        var measurements = seriesInfo.stream().map(s -> s.getBinding().getLabel()).toList();
        long[] bounds = {Long.MAX_VALUE, Long.MIN_VALUE};
        if (!measurements.isEmpty()) {
            query(IotdbQueries.selectTimeBounds(path, measurements), r -> {
                var fields = r.record().getFields();
                for (int i = 0; i + 1 < fields.size(); i += 2) {
                    var min = toLong(fields.get(i));
                    var max = toLong(fields.get(i + 1));
                    if (min != null) bounds[0] = Math.min(bounds[0], min);
                    if (max != null) bounds[1] = Math.max(bounds[1], max);
                }
            });
        }
        if (bounds[1] == Long.MIN_VALUE) {
            var now = ZonedDateTime.now(zoneId);
            return TimeRange.of(now.minusHours(24), now);
        }
        var endTime = ZonedDateTime.ofInstant(precision.toInstant(bounds[1]), zoneId);
        var startTime = ZonedDateTime.ofInstant(precision.toInstant(bounds[0]), zoneId);
        var dayBefore = endTime.minusHours(24);
        return TimeRange.of(startTime.isAfter(dayBefore) ? startTime : dayBefore, endTime);
    }

    private long countMax(String device, List<String> measurements, long b, long e) throws DataAdapterException {
        long[] max = {0};
        query(IotdbQueries.selectCount(device, measurements, b, e), r -> {
            for (var f : r.record().getFields()) {
                var v = toDouble(f);
                if (!Double.isNaN(v)) max[0] = Math.max(max[0], (long) v);
            }
        });
        return max[0];
    }

    private void resolveDataTypes(String device, List<String> measurements) throws DataAdapterException {
        boolean missing = measurements.stream().anyMatch(m -> !dataTypes.containsKey(device + "." + IotdbQueries.quoteNode(m)));
        if (missing) {
            query(IotdbQueries.showTimeseries(device + ".*"), r -> dataTypes.put(r.get("Timeseries"), r.get("DataType")));
        }
    }

    static Long toLong(Field field) {
        if (field == null || field.getDataType() == null) {
            return null;
        }
        try {
            return Long.parseLong(field.getStringValue());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static double toDouble(Field field) {
        if (field == null || field.getDataType() == null) {
            return Double.NaN;
        }
        return IotdbQueries.toDouble(field.getStringValue());
    }

    // endregion

    // region Session management

    /**
     * A row of a result set, with name-based access for SHOW statements.
     */
    record Row(RowRecord record, Map<String, Integer> columns) {
        String get(String column) {
            var idx = columns.get(column);
            if (idx == null || idx >= record.getFields().size()) {
                return null;
            }
            var f = record.getFields().get(idx);
            return (f == null || f.getDataType() == null) ? null : f.getStringValue();
        }
    }

    @FunctionalInterface
    interface RowHandler {
        void accept(Row row) throws Exception;
    }

    /**
     * Executes a statement and passes every row to the handler. The result set is always released.
     */
    void query(String sql, RowHandler handler) throws DataAdapterException {
        logger.debug(() -> "IoTDB query: " + sql);
        var pool = getSessionPool();
        SessionDataSetWrapper wrapper = null;
        try {
            wrapper = pool.executeQueryStatement(sql, adapterPrefs.queryTimeoutMs.get().longValue());
            var names = wrapper.getColumnNames();
            int offset = (!names.isEmpty() && "Time".equalsIgnoreCase(names.getFirst())) ? 1 : 0;
            var columns = new HashMap<String, Integer>();
            for (int i = offset; i < names.size(); i++) {
                columns.put(names.get(i), i - offset);
            }
            while (wrapper.hasNext()) {
                handler.accept(new Row(wrapper.next(), columns));
            }
        } catch (DataAdapterException e) {
            throw e;
        } catch (Exception e) {
            throw new FetchingDataFromAdapterException("Error executing IoTDB query [" + sql + "]: " + e.getMessage(), e);
        } finally {
            if (wrapper != null) {
                pool.closeResultSet(wrapper);
            }
        }
    }

    private SessionPool getSessionPool() throws DataAdapterException {
        ensureNotClosed();
        var pool = sessionPool;
        if (pool == null) {
            synchronized (this) {
                pool = sessionPool;
                if (pool == null) {
                    pool = sessionPool = buildPool();
                }
            }
        }
        return pool;
    }

    private SessionPool buildPool() throws DataAdapterException {
        if (nodeUrls.isEmpty()) {
            throw new InvalidAdapterParameterException("No IoTDB node address provided");
        }
        try {
            var builder = new SessionPool.Builder()
                    .nodeUrls(nodeUrls)
                    .user(user == null || user.isBlank() ? "root" : user)
                    .password(password != null ? password.toPlainText() : "")
                    .zoneId(zoneId)
                    .maxSize(adapterPrefs.maxPoolSize.get().intValue())
                    .fetchSize(adapterPrefs.fetchSize.get().intValue())
                    .connectionTimeoutInMs(adapterPrefs.connectionTimeoutMs.get().intValue())
                    .enableRedirection(nodeUrls.size() > 1)
                    .useSSL(useSsl);
            if (useSsl && trustStore != null && !trustStore.isBlank()) {
                builder.trustStore(trustStore);
                if (trustStorePwd != null) {
                    builder.trustStorePwd(trustStorePwd.toPlainText());
                }
            }
            return builder.build();
        } catch (Exception e) {
            throw new DataAdapterException("Failed to create IoTDB session pool: " + e.getMessage(), e);
        }
    }

    /**
     * Tests connectivity by running a cheap statement.
     *
     * @throws DataAdapterException if the server cannot be reached or rejects the credentials.
     */
    public void ping() throws DataAdapterException {
        query("SHOW VERSION", r -> {
        });
    }

    private void ensureNotClosed() {
        if (isClosed()) {
            throw new IllegalStateException("An attempt was made to use a closed adapter");
        }
    }

    @Override
    public void close() {
        var pool = sessionPool;
        sessionPool = null;
        if (pool != null) {
            try {
                pool.close();
            } catch (Exception e) {
                logger.warn("Error closing IoTDB session pool: " + e.getMessage());
            }
        }
        super.close();
    }

    // endregion

    // region Params

    @Override
    public Map<String, String> getParams() {
        var params = new HashMap<String, String>();
        params.put(NODE_URLS, String.join(",", nodeUrls));
        params.put(ZONE_ID, zoneId.toString());
        params.put(USE_SSL, Boolean.toString(useSsl));
        params.put(DATABASES, String.join(",", databaseFilter));
        if (user != null) params.put(USER, user);
        if (password != null) params.put(PASSWORD, password.getObfuscated());
        if (trustStore != null) params.put(TRUST_STORE, trustStore);
        if (trustStorePwd != null) params.put(TRUST_STORE_PWD, trustStorePwd.getObfuscated());
        return params;
    }

    @Override
    public void loadParams(Map<String, String> params) throws DataAdapterException {
        if (params == null) {
            throw new InvalidAdapterParameterException("Could not find parameter list for adapter " + getSourceName());
        }
        var obfuscator = userPrefs.getObfuscator();
        nodeUrls = IotdbQueries.parseList(mapParameter(params, NODE_URLS));
        zoneId = mapParameter(params, ZONE_ID, ZoneId::of);
        useSsl = Boolean.parseBoolean(params.getOrDefault(USE_SSL, "false"));
        databaseFilter = IotdbQueries.parseList(params.get(DATABASES));
        user = params.get(USER);
        trustStore = params.get(TRUST_STORE);
        password = params.containsKey(PASSWORD) ? obfuscator.fromObfuscatedText(params.get(PASSWORD)) : null;
        trustStorePwd = params.containsKey(TRUST_STORE_PWD) ? obfuscator.fromObfuscatedText(params.get(TRUST_STORE_PWD)) : null;
    }

    // endregion

    @Override
    public String getEncoding() {
        return StandardCharsets.UTF_8.name();
    }

    @Override
    public ZoneId getTimeZoneId() {
        return zoneId;
    }

    @Override
    public String getSourceName() {
        return "[IoTDB] " + (nodeUrls.isEmpty() ? "???" : String.join(", ", nodeUrls)) +
                (databaseFilter.isEmpty() ? "" : " " + databaseFilter) +
                " (" + zoneId + ")";
    }

    List<String> getNodeUrls() {
        return nodeUrls;
    }

    List<String> getDatabaseFilter() {
        return databaseFilter;
    }

    TimestampPrecision getTimestampPrecision() {
        return adapterPrefs.timestampPrecision.get();
    }
}
