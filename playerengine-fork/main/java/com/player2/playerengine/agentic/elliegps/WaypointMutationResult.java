package com.player2.playerengine.agentic.elliegps;

import java.util.Objects;

public record WaypointMutationResult(WaypointMutationStatus status, WaypointRecord previous, WaypointRecord current) {
   public WaypointMutationResult(WaypointMutationStatus status, WaypointRecord previous, WaypointRecord current) {
      status = Objects.requireNonNull(status, "status");
      this.status = status;
      this.previous = previous;
      this.current = current;
   }
}
