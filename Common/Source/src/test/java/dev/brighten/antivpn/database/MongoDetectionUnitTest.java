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

package dev.brighten.antivpn.database;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.MongoDatabase;
import dev.brighten.antivpn.AntiVPN;
import dev.brighten.antivpn.api.Detection;
import dev.brighten.antivpn.api.DetectionType;
import dev.brighten.antivpn.api.VPNConfig;
import dev.brighten.antivpn.api.VPNExecutor;
import dev.brighten.antivpn.database.mongo.MongoVPN;
import dev.brighten.antivpn.database.mongo.version.MongoFourth;
import java.lang.reflect.Field;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MongoDetectionUnitTest {

  private VPNExecutor vpnExecutor;
  private MongoVPN mongoVPN;

  @BeforeEach
  void setUp() throws Exception {
    AntiVPN antiVPN = mock(AntiVPN.class);
    VPNConfig vpnConfig = mock(VPNConfig.class);
    vpnExecutor =
        new VPNExecutor() {
          @Override
          public void registerListeners() {}

          @Override
          public void log(Level level, String log, Object... objects) {}

          @Override
          public void log(String log, Object... objects) {}

          @Override
          public void logException(String message, Throwable ex) {}

          @Override
          public void runCommand(String command) {}

          @Override
          public void disablePlugin() {}
        };

    when(antiVPN.getVpnConfig()).thenReturn(vpnConfig);
    when(antiVPN.getExecutor()).thenReturn(vpnExecutor);
    when(vpnConfig.isDatabaseEnabled()).thenReturn(true);

    setAntiVpnInstance(antiVPN);

    mongoVPN = new MongoVPN();
  }

  @AfterEach
  void tearDown() throws Exception {
    mongoVPN.shutdown();
    vpnExecutor.getThreadExecutor().shutdownNow();
    assertTrue(
        vpnExecutor.getThreadExecutor().awaitTermination(5, TimeUnit.SECONDS),
        "Expected executor to terminate cleanly");
    setAntiVpnInstance(null);
  }

  @SuppressWarnings("unchecked")
  @Test
  void saveAndQueryDetectionsWorkWithMongoCollection() {
    MongoCollection<Document> detectionsCol = mock(MongoCollection.class);
    mongoVPN.detectionsCollection = detectionsCol;

    UUID uuid = UUID.randomUUID();
    Detection detection =
        new Detection(1_700_000_000_123L, uuid, "MongoUser", "Hosting", DetectionType.PROXY);

    mongoVPN.saveDetection(detection);

    ArgumentCaptor<Document> docCaptor = ArgumentCaptor.forClass(Document.class);
    verify(detectionsCol).insertOne(docCaptor.capture());

    Document inserted = docCaptor.getValue();
    assertEquals(1_700_000_000_123L, inserted.getLong("timestamp"));
    assertEquals(uuid.toString(), inserted.getString("uuid"));
    assertEquals("MongoUser", inserted.getString("username"));
    assertEquals("Hosting", inserted.getString("reason"));
    assertEquals("PROXY", inserted.getString("type"));

    FindIterable<Document> iterable = mockFindIterable(List.of(inserted));
    when(detectionsCol.find(any(Bson.class))).thenReturn(iterable);
    when(detectionsCol.find()).thenReturn(iterable);

    List<Detection> byUuid = mongoVPN.getDetections(uuid);
    assertEquals(List.of(detection), byUuid);

    List<Detection> byUsername = mongoVPN.getDetections("mongouser");
    assertEquals(List.of(detection), byUsername);

    List<Detection> byType = mongoVPN.getDetections(DetectionType.PROXY);
    assertEquals(List.of(detection), byType);

    List<Detection> recent = mongoVPN.getRecentDetections(5);
    assertEquals(List.of(detection), recent);
  }

  @SuppressWarnings("unchecked")
  @Test
  void mongoFourthCreatesExpectedIndexesAndRecordsVersion() {
    MongoCollection<Document> detectionsCol = mock(MongoCollection.class);
    MongoCollection<Document> versionCol = mock(MongoCollection.class);
    MongoDatabase mongoDatabase = mock(MongoDatabase.class);

    when(mongoDatabase.getCollection("version")).thenReturn(versionCol);
    FindIterable<Document> emptyVersionIterable = mock(FindIterable.class);
    when(versionCol.find(any(Bson.class))).thenReturn(emptyVersionIterable);
    when(emptyVersionIterable.first()).thenReturn(null);

    mongoVPN.detectionsCollection = detectionsCol;
    mongoVPN.antivpnDatabase = mongoDatabase;

    MongoFourth migration = new MongoFourth();
    assertEquals(3, migration.versionNumber());
    assertTrue(migration.needsUpdate(mongoVPN));

    migration.update(mongoVPN);

    verify(detectionsCol, times(4)).createIndex(any(Bson.class));
    ArgumentCaptor<Document> versionCaptor = ArgumentCaptor.forClass(Document.class);
    verify(versionCol).insertOne(versionCaptor.capture());
    assertEquals(3, versionCaptor.getValue().getInteger("version"));
  }

  @SuppressWarnings("unchecked")
  private static FindIterable<Document> mockFindIterable(List<Document> docs) {
    FindIterable<Document> iterable = mock(FindIterable.class);
    when(iterable.sort(any(Bson.class))).thenReturn(iterable);
    when(iterable.limit(anyInt())).thenReturn(iterable);
    when(iterable.iterator())
        .thenAnswer(
            invocation -> {
              Iterator<Document> delegate = docs.iterator();
              MongoCursor<Document> cursor = mock(MongoCursor.class);
              when(cursor.hasNext()).thenAnswer(i -> delegate.hasNext());
              when(cursor.next()).thenAnswer(i -> delegate.next());
              return cursor;
            });
    return iterable;
  }

  private static void setAntiVpnInstance(AntiVPN instance) throws Exception {
    Field instanceField = AntiVPN.class.getDeclaredField("INSTANCE");
    instanceField.setAccessible(true);
    instanceField.set(null, instance);
  }
}
