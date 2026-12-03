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

package dev.brighten.antivpn.database.local.version;

import dev.brighten.antivpn.AntiVPN;
import dev.brighten.antivpn.database.DatabaseException;
import dev.brighten.antivpn.database.VPNDatabase;
import dev.brighten.antivpn.database.sql.utils.Query;
import dev.brighten.antivpn.database.version.Version;
import java.sql.SQLException;

public class Fourth extends First implements Version<VPNDatabase> {

  @Override
  public void update(VPNDatabase database) throws DatabaseException {
    try {
      AntiVPN.getInstance().getExecutor().log("Creating detections table...");
      try (var statement =
          Query.prepare(
              "CREATE TABLE IF NOT EXISTS `detections` ("
                  + "`id` BIGINT AUTO_INCREMENT PRIMARY KEY, "
                  + "`timestamp` TIMESTAMP(3) NOT NULL, "
                  + "`uuid` VARCHAR(36), "
                  + "`username` VARCHAR(64) NOT NULL, "
                  + "`reason` TEXT, "
                  + "`type` VARCHAR(16) NOT NULL)")) {
        statement.execute();
      }

      createDetectionIndex("detections_timestamp_1", "`timestamp`");
      createDetectionIndex("detections_uuid_1", "`uuid`");
      createDetectionIndex("detections_username_1", "`username`");
      createDetectionIndex("detections_type_1", "`type`");

      try (var statement =
          Query.prepare("INSERT INTO `database_version` (`version`) VALUES (?)")
              .append(versionNumber())) {
        statement.execute();
      }
    } catch (SQLException e) {
      throw new DatabaseException("Failed to update database to version 3", e);
    }
  }

  private void createDetectionIndex(String indexName, String columnList) throws SQLException {
    if (hasIndex("detections", indexName)) {
      return;
    }

    try (var statement =
        Query.prepare(
            String.format("CREATE INDEX `%s` ON `detections` (%s)", indexName, columnList))) {
      statement.execute();
    }
  }

  @Override
  public int versionNumber() {
    return 3;
  }

  @Override
  public boolean needsUpdate(VPNDatabase database) {
    try (var statement = Query.prepare("select * from `database_version` where version = 3")) {
      try (var set = statement.executeQuery()) {
        return !set.next();
      }
    } catch (SQLException e) {
      return true;
    }
  }
}
