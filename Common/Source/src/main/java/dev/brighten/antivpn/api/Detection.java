/*
 * Copyright 2026 Dawson Hessler
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.brighten.antivpn.api;

import dev.brighten.antivpn.web.objects.VPNResponse;
import java.util.Optional;
import java.util.UUID;

public record Detection(
    long timestamp, UUID uuid, String username, String reason, DetectionType type) {

  public static Optional<Detection> from(APIPlayer player, CheckResult result) {
    return from(player, result, System.currentTimeMillis());
  }

  public static Optional<Detection> from(APIPlayer player, CheckResult result, long timestamp) {
    if (player == null || result == null) {
      return Optional.empty();
    }

    Optional<DetectionType> typeOpt = DetectionType.fromResultType(result.resultType());
    if (typeOpt.isEmpty()) {
      return Optional.empty();
    }

    DetectionType type = typeOpt.get();
    String username =
        (player.getName() != null && !player.getName().isBlank()) ? player.getName() : "Unknown";
    String reason = resolveReason(type, result.response());

    return Optional.of(new Detection(timestamp, player.getUuid(), username, reason, type));
  }

  private static String resolveReason(DetectionType type, VPNResponse response) {
    if (response == null) {
      return "Unknown";
    }
    return switch (type) {
      case PROXY -> {
        String method = response.getMethod();
        yield (method != null && !method.isBlank()) ? method : "Unknown";
      }
      case COUNTRY -> {
        String countryName = response.getCountryName();
        String countryCode = response.getCountryCode();
        boolean hasName =
            countryName != null && !countryName.isBlank() && !"N/A".equalsIgnoreCase(countryName);
        boolean hasCode =
            countryCode != null && !countryCode.isBlank() && !"N/A".equalsIgnoreCase(countryCode);
        if (hasName && hasCode) {
          yield countryName + " (" + countryCode + ")";
        } else if (hasName) {
          yield countryName;
        } else if (hasCode) {
          yield countryCode;
        } else if (countryName != null && !countryName.isBlank()) {
          yield countryName;
        } else if (countryCode != null && !countryCode.isBlank()) {
          yield countryCode;
        } else {
          yield "Unknown";
        }
      }
    };
  }
}
