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

import eu.binjr.core.data.adapters.SourceBinding;
import eu.binjr.core.data.adapters.TimeSeriesBinding;
import eu.binjr.core.data.workspace.TimeSeriesInfo;
import eu.binjr.core.preferences.UserPreferences;
import org.apache.iotdb.session.Session;
import org.apache.tsfile.enums.TSDataType;
import org.junit.jupiter.api.*;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end test against a real IoTDB server. Requires Docker; run with {@code ./gradlew :binjr-adapter-iotdb:test -PiotdbIT}.
 */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class IotdbAdapterIT {
    static final long T0 = 1_700_000_000_000L;
    static final int N = 20_000;

    static final GenericContainer<?> IOTDB = new GenericContainer<>(System.getProperty("iotdb.image", "apache/iotdb:2.0.12-standalone"))
            .withExposedPorts(6667)
            // the image binds the RPC service to 127.0.0.1 by default, unreachable through the port mapping
            .withEnv("dn_rpc_address", "0.0.0.0")
            .waitingFor(Wait.forLogMessage(".*Congratulations, IoTDB DataNode is set up successfully.*", 1))
            .withStartupTimeout(Duration.ofMinutes(3));

    IotdbAdapter adapter;

    @BeforeAll
    void setUp() throws Exception {
        // -Diotdb.url=host:port targets an existing server instead of starting a container
        var url = System.getProperty("iotdb.url");
        if (url == null || url.isBlank()) {
            IOTDB.start();
            var host = "localhost".equals(IOTDB.getHost()) ? "127.0.0.1" : IOTDB.getHost();
            url = host + ":" + IOTDB.getMappedPort(6667);
        }
        // The RPC service may need a few more seconds after the start-up log line
        Session opened = null;
        for (int attempt = 0; opened == null; attempt++) {
            var s = new Session.Builder().nodeUrls(List.of(url)).username("root").password("root")
                    .enableRedirection(false).build();
            try {
                s.open();
                opened = s;
            } catch (Exception e) {
                System.err.println("open attempt " + attempt + ": " + e + " / " + e.getCause());
                if (attempt >= 60) throw e;
                Thread.sleep(1000);
            }
        }
        try (var session = opened) {
            session.executeNonQueryStatement("CREATE DATABASE root.plant");
            session.executeNonQueryStatement("CREATE DATABASE root.other");
            session.executeNonQueryStatement("CREATE TIMESERIES root.plant.line1.motor.temp WITH DATATYPE=DOUBLE");
            session.executeNonQueryStatement("CREATE TIMESERIES root.plant.line1.motor.running WITH DATATYPE=BOOLEAN");
            session.executeNonQueryStatement("CREATE TIMESERIES root.plant.line1.motor.label WITH DATATYPE=TEXT");
            session.executeNonQueryStatement("CREATE TIMESERIES root.other.d.v WITH DATATYPE=INT32");
            for (int i = 0; i < N; i++) {
                session.insertRecord("root.plant.line1.motor", T0 + i * 1000L,
                        List.of("temp", "running", "label"),
                        List.of(TSDataType.DOUBLE, TSDataType.BOOLEAN, TSDataType.TEXT),
                        (double) i, i % 2 == 0, "x");
            }
            session.insertRecord("root.other.d", T0, List.of("v"), List.of(TSDataType.INT32), 42);
        }
        var obf = UserPreferences.getInstance().getObfuscator();
        adapter = new IotdbAdapter(List.of(url), "root", obf.fromPlainText("root"), ZoneId.of("UTC"),
                false, null, null, List.of("root.plant"));
        adapter.ping();
    }

    @AfterAll
    void tearDown() {
        if (adapter != null) adapter.close();
        if (IOTDB.isRunning()) IOTDB.stop();
    }

    @Test
    void treeIsHierarchicalLazyAndFiltered() throws Exception {
        var root = adapter.getBindingTree();
        assertEquals(1, root.getInternalChildren().size(), "database filter must hide root.other");
        var db = (LazyTreeItem) root.getInternalChildren().getFirst();
        assertEquals("root.plant", db.getValue().getPath());
        assertFalse(db.isLoaded());
        var line1 = db.getChildren().getFirst();
        assertEquals("line1", line1.getValue().getLabel());
        var motor = line1.getChildren().getFirst();
        assertEquals("motor", motor.getValue().getLabel());
        var leaves = motor.getChildren().stream().map(c -> c.getValue().getLabel()).sorted().toList();
        assertEquals(List.of("running", "temp"), leaves, "TEXT series must be skipped");
        assertTrue(motor.getChildren().stream().allMatch(c -> c.isLeaf()));
        assertEquals("root.plant.line1.motor", motor.getChildren().getFirst().getValue().getPath());
    }

    @Test
    void rawFetchWhenBelowThreshold() throws Exception {
        var infos = infos("temp", "running");
        var data = adapter.fetchData("root.plant.line1.motor",
                Instant.ofEpochMilli(T0), Instant.ofEpochMilli(T0 + 100_000), infos, true);
        assertEquals(100, data.get(infos.get(0)).size());
        assertEquals(99.0, data.get(infos.get(0)).getSample(99).getYValue());
        assertEquals(1.0, data.get(infos.get(1)).getSample(0).getYValue());
    }

    @Test
    void aggregatedFetchWhenAboveThreshold() throws Exception {
        var infos = infos("temp", "running");
        var data = adapter.fetchData("root.plant.line1.motor",
                Instant.ofEpochMilli(T0), Instant.ofEpochMilli(T0 + N * 1000L), infos, true);
        int max = ((IotdbAdapterPreferences) adapter.getAdapterInfo().getPreferences()).maxSamplesAllowed.get().intValue();
        int size = data.get(infos.get(0)).size();
        assertTrue(size > 0 && size <= max, "expected down-sampled series, got " + size);
        assertTrue(data.get(infos.get(1)).size() > 0);
    }

    @Test
    void initialTimeRange() throws Exception {
        var range = adapter.getInitialTimeRange("root.plant.line1.motor", infos("temp"));
        assertEquals(Instant.ofEpochMilli(T0 + (N - 1) * 1000L), range.getEnd().toInstant());
    }

    @Test
    void paramsRoundTrip() throws Exception {
        var copy = new IotdbAdapter();
        copy.loadParams(adapter.getParams());
        assertEquals(adapter.getNodeUrls(), copy.getNodeUrls());
        assertEquals(adapter.getDatabaseFilter(), copy.getDatabaseFilter());
        assertEquals(adapter.getSourceName(), copy.getSourceName());
        copy.ping();
        copy.close();
    }

    private List<TimeSeriesInfo<Double>> infos(String... measurements) {
        return java.util.Arrays.stream(measurements).map(m -> TimeSeriesInfo.fromBinding((SourceBinding<Double>)
                new TimeSeriesBinding.Builder().withAdapter(adapter).withLabel(m).withPath("root.plant.line1.motor").build())).toList();
    }
}
