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

import eu.binjr.core.data.adapters.DataAdapter;
import eu.binjr.core.data.exceptions.CannotInitializeDataAdapterException;
import eu.binjr.core.data.exceptions.DataAdapterException;
import eu.binjr.core.dialogs.DataAdapterDialog;
import eu.binjr.core.preferences.UserPreferences;
import eu.binjr.sources.iotdb.api.IotdbQueries;
import javafx.geometry.HPos;
import javafx.geometry.Insets;
import javafx.geometry.VPos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.stage.FileChooser;

import java.net.URI;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.prefs.Preferences;

/**
 * Dialog used to connect to an IoTDB server or cluster.
 * <p>
 * The address field accepts one or several nodes: {@code iotdb://host1:6667,host2:6667}
 * (the {@code iotdb://} prefix and the default port 6667 are optional).
 */
public class IotdbAdapterDialog extends DataAdapterDialog<URI> {
    static final String SCHEME = "iotdb://";
    private static final int DEFAULT_PORT = 6667;
    private static final Preferences lastUsed = Preferences.userNodeForPackage(IotdbAdapterDialog.class);

    private final TextField userField = new TextField();
    private final PasswordField passwordField = new PasswordField();
    private final TextField databasesField = new TextField();
    private final CheckBox sslCheckBox = new CheckBox("Use SSL/TLS");
    private final TextField trustStoreField = new TextField();
    private final PasswordField trustStorePwdField = new PasswordField();

    public IotdbAdapterDialog(Node owner) {
        super(owner, Mode.URI, "mostRecentIotdbUrls", true);
        setDialogHeaderText("Connect to an Apache IoTDB server or cluster");
        setUriLabelInlineHelp("One or more IoTDB nodes, e.g. iotdb://host1:6667,host2:6667");

        userField.setText(lastUsed.get("user", "root"));
        userField.setPromptText("root");
        databasesField.setText(lastUsed.get("databases", ""));
        databasesField.setPromptText("All databases (or e.g. root.sg1, root.sg2)");
        sslCheckBox.setSelected(lastUsed.getBoolean("useSsl", false));
        trustStoreField.setText(lastUsed.get("trustStore", ""));
        trustStoreField.setPromptText("Trust store path (optional)");
        trustStorePwdField.setPromptText("Trust store password");

        var browse = new Button("...");
        browse.setOnAction(e -> {
            var chooser = new FileChooser();
            chooser.setTitle("Select trust store");
            var f = chooser.showOpenDialog(getDialogPane().getScene().getWindow());
            if (f != null) {
                trustStoreField.setText(f.getPath());
            }
        });
        HBox.setHgrow(trustStoreField, Priority.ALWAYS);
        var trustBox = new HBox(5, trustStoreField, browse, trustStorePwdField);
        trustBox.disableProperty().bind(sslCheckBox.selectedProperty().not());

        int row = 2;
        addRow(row++, "User:", userField);
        addRow(row++, "Password:", passwordField);
        addRow(row++, "Databases:", databasesField);
        addRow(row++, "Security:", sslCheckBox);
        addRow(row, "Trust store:", trustBox);
    }

    private void addRow(int row, String label, Node control) {
        var l = new Label(label);
        GridPane.setConstraints(l, 0, row, 1, 1, HPos.LEFT, VPos.CENTER, Priority.ALWAYS, Priority.ALWAYS, new Insets(4, 0, 4, 0));
        GridPane.setConstraints(control, 1, row, 1, 1, HPos.LEFT, VPos.CENTER, Priority.ALWAYS, Priority.ALWAYS, new Insets(4, 0, 4, 0));
        getParamsGridPane().getChildren().addAll(l, control);
    }

    /**
     * Parses the address field into a list of "host:port" node URLs.
     */
    static List<String> parseNodeUrls(String address) {
        var s = address == null ? "" : address.trim();
        if (s.regionMatches(true, 0, SCHEME, 0, SCHEME.length())) {
            s = s.substring(SCHEME.length());
        }
        if (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return IotdbQueries.parseList(s).stream()
                .map(n -> n.contains(":") ? n : n + ":" + DEFAULT_PORT)
                .toList();
    }

    @Override
    protected Collection<DataAdapter> getDataAdapters() throws DataAdapterException {
        var nodes = parseNodeUrls(getSourceUri());
        if (nodes.isEmpty()) {
            throw new CannotInitializeDataAdapterException("Please provide at least one IoTDB node address (host:port)");
        }
        // Normalize so that the address can be stored in the MRU list as a valid URI
        setSourceUri(SCHEME + String.join(",", nodes));
        var obfuscator = UserPreferences.getInstance().getObfuscator();
        var adapter = new IotdbAdapter(
                nodes,
                userField.getText(),
                obfuscator.fromPlainText(passwordField.getText()),
                ZoneId.of(getSourceTimezone()),
                sslCheckBox.isSelected(),
                trustStoreField.getText().isBlank() ? null : trustStoreField.getText().trim(),
                trustStorePwdField.getText().isEmpty() ? null : obfuscator.fromPlainText(trustStorePwdField.getText()),
                IotdbQueries.parseList(databasesField.getText()));
        try {
            adapter.ping();
        } catch (DataAdapterException e) {
            adapter.close();
            throw new CannotInitializeDataAdapterException("Cannot connect to IoTDB: " + e.getMessage(), e);
        }
        lastUsed.put("user", userField.getText());
        lastUsed.put("databases", databasesField.getText());
        lastUsed.putBoolean("useSsl", sslCheckBox.isSelected());
        lastUsed.put("trustStore", trustStoreField.getText());
        return List.of(adapter);
    }
}
