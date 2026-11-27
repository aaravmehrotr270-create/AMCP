package com.player2.playerengine.agentic.elliegps;

import java.util.Objects;

public record WaypointCountResult(int count, WaypointSearchStatus status) {
   public WaypointCountResult(int count, WaypointSearchStatus status) {
      if (count < 0) {
         throw new IllegalArgumentException("count must be non-negative");
      } else {
         status = Objects.requireNonNull(status, "status");
         this.count = count;
         this.status = status;
      }
   }
}
