# binjr-adapter-iotdb

A [binjr](https://binjr.eu) data adapter for [Apache IoTDB](https://iotdb.apache.org) 2.x (tree model, `root.*`),
using the native Java Session API (`org.apache.iotdb:iotdb-session`).

## Features

- Connects to a single node or a cluster: `iotdb://host1:6667,host2:6667` (prefix and default port 6667 optional).
- User/password authentication, optional SSL/TLS with a trust store.
- Hierarchical, lazily loaded tree: *Database → path nodes / devices → measurements*. Children are only queried
  when a node is expanded (or dropped onto a chart).
- Optional database filter (e.g. `root.plant, root.lab`); empty shows every database of the server.
- Numeric types (`INT32`, `INT64`, `FLOAT`, `DOUBLE`, `TIMESTAMP`) and `BOOLEAN` (as 0/1). `TEXT`/`BLOB`/`STRING` are hidden.
- Server-side down-sampling: when a requested interval holds more than *maxSamplesAllowed* points, data is
  fetched with `GROUP BY` time windows (`avg`, `last_value` for booleans); zooming in returns raw data.
- All series of the same device are retrieved with a single query.
- Connection settings (password obfuscated) are saved with binjr workspaces.

## Preferences (Settings → Data adapters → Apache IoTDB)

| Preference | Default | Description |
|---|---|---|
| `maxSamplesAllowed` | 5000 | Above this count per series, aggregate server side |
| `disableServerSideDownsampling` | false | Always fetch raw data |
| `timestampPrecision` | Milliseconds | Must match server `timestamp_precision` |
| `fetchSize` | 10000 | Rows per round trip |
| `maxPoolSize` | 4 | Sessions in the pool |
| `connectionTimeoutMs` / `queryTimeoutMs` | 10000 / 60000 | Timeouts |

## Multiple databases / servers

One source = one server or cluster, showing all (or the filtered) databases. To browse several independent IoTDB
installations, add one source per installation from *Sources → Apache IoTDB*.

## Build & test

```sh
./gradlew :binjr-adapter-iotdb:build                 # unit tests
./gradlew :binjr-adapter-iotdb:test -PiotdbIT        # + integration tests (needs Docker)
```

Integration tests start `apache/iotdb:2.0.12-standalone` with Testcontainers (override with `-Diotdb.image=...`).

## Limitations

- Table model (`TableSession`, IoTDB 2.x) is not supported.
- Filtering the source tree with the search box loads the branches it visits.
