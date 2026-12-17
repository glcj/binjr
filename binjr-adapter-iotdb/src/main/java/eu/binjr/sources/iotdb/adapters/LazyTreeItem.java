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

import eu.binjr.common.logging.Logger;
import eu.binjr.core.data.adapters.SourceBinding;
import javafx.collections.ObservableList;
import javafx.scene.control.TreeItem;
import org.eclipse.fx.ui.controls.tree.FilterableTreeItem;

import java.util.List;

/**
 * A {@link FilterableTreeItem} whose children are only fetched from IoTDB the first time they are requested
 * (i.e. when the node is expanded, or when binjr walks the branch to collect its leaves).
 */
public class LazyTreeItem extends FilterableTreeItem<SourceBinding> {
    private static final Logger logger = Logger.create(LazyTreeItem.class);

    @FunctionalInterface
    public interface ChildrenLoader {
        List<TreeItem<SourceBinding>> load(LazyTreeItem parent) throws Exception;
    }

    private ChildrenLoader loader;
    private boolean loaded = false;

    public LazyTreeItem(SourceBinding value, ChildrenLoader loader) {
        super(value);
        this.loader = loader;
    }

    @Override
    public boolean isLeaf() {
        return loaded && getInternalChildren().isEmpty();
    }

    @Override
    public ObservableList<TreeItem<SourceBinding>> getChildren() {
        ensureLoaded();
        return super.getChildren();
    }

    /**
     * @return true if the children of this node have already been fetched.
     */
    public boolean isLoaded() {
        return loaded;
    }

    private void ensureLoaded() {
        // loader is null while the super constructor runs
        if (loaded || loader == null) {
            return;
        }
        loaded = true;
        try {
            getInternalChildren().setAll(loader.load(this));
        } catch (Exception e) {
            logger.error("Failed to load children for " + getValue().getPath() + ": " + e.getMessage());
            logger.debug("Stack trace", e);
        } finally {
            loader = null;
        }
    }
}
