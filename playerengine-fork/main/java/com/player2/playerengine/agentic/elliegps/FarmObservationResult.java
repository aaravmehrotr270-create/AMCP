package com.player2.playerengine.agentic.elliegps;

import java.util.Objects;

public record FarmObservationResult(FarmObservationStatus status, FarmWaypointObservation observation, String controlledReason) {
   public static final int MAX_REASON_LENGTH = 160;

   public FarmObservationResult(FarmObservationStatus status, FarmWaypointObservation observation, String controlledReason) {
      status = Objects.requireNonNull(status, "status");
      if (status == FarmObservationStatus.OBSERVED != (observation != null)) {
         throw new IllegalArgumentException("only OBSERVED results carry an observation");
      } else {
         controlledReason = bound(controlledReason);
         this.status = status;
         this.observation = observation;
         this.controlledReason = controlledReason;
      }
   }

   private static String bound(String reason) {
      String value = reason == null ? "" : reason.strip();
      return value.length() <= 160 ? value : value.substring(0, 160);
   }
}
