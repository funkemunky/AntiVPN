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

import java.util.Locale;
import java.util.Optional;

public enum DetectionType {
  PROXY,
  COUNTRY;

  public static Optional<DetectionType> fromResultType(ResultType resultType) {
    if (resultType == null) {
      return Optional.empty();
    }
    return switch (resultType) {
      case DENIED_PROXY -> Optional.of(PROXY);
      case DENIED_COUNTRY -> Optional.of(COUNTRY);
      default -> Optional.empty();
    };
  }

  public static Optional<DetectionType> fromString(String value) {
    if (value == null || value.isBlank()) {
      return Optional.empty();
    }
    try {
      return Optional.of(DetectionType.valueOf(value.trim().toUpperCase(Locale.ROOT)));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }
}
