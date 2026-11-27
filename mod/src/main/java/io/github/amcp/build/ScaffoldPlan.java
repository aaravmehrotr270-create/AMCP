package io.github.amcp.build;

import java.util.List;

public record ScaffoldPlan(List<ScaffoldCell> cells) {
    public ScaffoldPlan {
        cells = cells == null ? List.of() : List.copyOf(cells);
    }

    public int count() {
        return cells.size();
    }
}
