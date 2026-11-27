package com.player2.playerengine.agentic.elliegps;

import java.util.List;
import java.util.Objects;

public record WaypointSearchResult(List<WaypointRecord> records, WaypointSearchStatus status) {
   public WaypointSearchResult(List<WaypointRecord> records, WaypointSearchStatus status) {
      records = List.copyOf(Objects.requireNonNull(records, "records"));
      status = Objects.requireNonNull(status, "status");
      this.records = records;
      this.status = status;
   }
}
