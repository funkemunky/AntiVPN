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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import dev.brighten.antivpn.AntiVPN;
import dev.brighten.antivpn.database.local.H2VPN;
import dev.brighten.antivpn.database.sql.utils.MySQL;
import dev.brighten.antivpn.web.objects.VPNResponse;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DetectionRecordingTest {

  @TempDir Path pluginFolder;

  private VPNConfig vpnConfig;
  private PlayerExecutor playerExecutor;
  private StubVPNExecutor vpnExecutor;
  private H2VPN database;

  @BeforeEach
  void setUp() throws Exception {
    APIPlayer.checkResultCache.invalidateAll();

    AntiVPN antiVPN = mock(AntiVPN.class);
    vpnConfig = mock(VPNConfig.class);
    playerExecutor = mock(PlayerExecutor.class);
    vpnExecutor = new StubVPNExecutor();

    when(antiVPN.getVpnConfig()).thenReturn(vpnConfig);
    when(antiVPN.getPlayerExecutor()).thenReturn(playerExecutor);
    when(antiVPN.getExecutor()).thenReturn(vpnExecutor);
    when(antiVPN.getPluginFolder()).thenReturn(pluginFolder.toFile());

    when(vpnConfig.isDatabaseEnabled()).thenReturn(true);
    when(vpnConfig.getUsername()).thenReturn("sa");
    when(vpnConfig.getPassword()).thenReturn("");
    when(vpnConfig.getPrefixWhitelists()).thenReturn(Collections.emptyList());
    when(vpnConfig.getCountryList()).thenReturn(Collections.emptyList());
    when(vpnConfig.getWhitelistCountries()).thenReturn(true);
    when(vpnConfig.isKickPlayers()).thenReturn(true);
    when(vpnConfig.isAlertToSTaff()).thenReturn(true);
    when(vpnConfig.isCommandsEnabled()).thenReturn(false);
    when(vpnConfig.commands()).thenReturn(Collections.emptyList());
    when(vpnConfig.countryKickCommands()).thenReturn(Collections.emptyList());
    when(vpnConfig.getKickMessage()).thenReturn("Blocked proxy");
    when(vpnConfig.getCountryVanillaKickReason()).thenReturn("Blocked country %country%");
    when(vpnConfig.getAlertMsg()).thenReturn("%player% alerted (%reason%)");
    when(playerExecutor.getOnlinePlayers()).thenReturn(Collections.emptyList());
    when(playerExecutor.getPlayer(any(UUID.class))).thenReturn(Optional.empty());

    setAntiVpnInstance(antiVPN);

    database = new H2VPN();
    when(antiVPN.getDatabase()).thenReturn(database);
    database.init();
  }

  @AfterEach
  void tearDown() throws Exception {
    APIPlayer.checkResultCache.invalidateAll();
    if (database != null) {
      database.shutdown();
    }
    MySQL.shutdown();
    if (vpnExecutor != null) {
      vpnExecutor.getThreadExecutor().shutdownNow();
      assertTrue(
          vpnExecutor.getThreadExecutor().awaitTermination(5, TimeUnit.SECONDS),
          "Expected executor to terminate cleanly");
    }
    setAntiVpnInstance(null);
  }

  @Test
  void detectionFromExtractsFieldsForProxyAndCountryAndIgnoresAllowed() throws Exception {
    UUID uuid = UUID.randomUUID();
    APIPlayer player = new RecordingPlayer(uuid, "Tester", InetAddress.getByName("10.0.0.1"));

    VPNResponse proxyResp =
        VPNResponse.builder()
            .ip("10.0.0.1")
            .method("Hosting")
            .countryName("United States")
            .countryCode("US")
            .city("Ashburn")
            .proxy(true)
            .success(true)
            .build();

    Optional<Detection> proxyDetection =
        Detection.from(player, new CheckResult(proxyResp, ResultType.DENIED_PROXY, false), 12345L);
    assertTrue(proxyDetection.isPresent());
    assertEquals(
        new Detection(12345L, uuid, "Tester", "Hosting", DetectionType.PROXY),
        proxyDetection.get());

    VPNResponse countryResp =
        VPNResponse.builder()
            .ip("10.0.0.2")
            .method("N/A")
            .countryName("Germany")
            .countryCode("DE")
            .city("Berlin")
            .proxy(false)
            .success(true)
            .build();

    Optional<Detection> countryDetection =
        Detection.from(
            player, new CheckResult(countryResp, ResultType.DENIED_COUNTRY, false), 67890L);
    assertTrue(countryDetection.isPresent());
    assertEquals(
        new Detection(67890L, uuid, "Tester", "Germany (DE)", DetectionType.COUNTRY),
        countryDetection.get());

    assertTrue(
        Detection.from(player, new CheckResult(countryResp, ResultType.ALLOWED, false), 1L)
            .isEmpty());
    assertTrue(
        Detection.from(player, new CheckResult(null, ResultType.WHITELISTED, false), 1L).isEmpty());
    assertTrue(
        Detection.from(player, new CheckResult(null, ResultType.API_FAILURE, false), 1L).isEmpty());
    assertTrue(
        Detection.from(player, new CheckResult(null, ResultType.UNKNOWN, false), 1L).isEmpty());
  }

  @Test
  void checkPlayerSavesProxyDetectionToDatabase() throws Exception {
    UUID uuid = UUID.randomUUID();
    String ip = "203.0.113.10";
    vpnExecutor.nextResponse =
        VPNResponse.builder()
            .ip(ip)
            .method("VPN")
            .countryName("Netherlands")
            .countryCode("NL")
            .city("Amsterdam")
            .proxy(true)
            .success(true)
            .build();

    RecordingPlayer player = new RecordingPlayer(uuid, "VpnPlayer", InetAddress.getByName(ip));
    long before = System.currentTimeMillis();

    player.checkPlayer();

    awaitCondition(() -> !database.getDetections(uuid).isEmpty());
    long after = System.currentTimeMillis();

    List<Detection> detections = database.getDetections(uuid);
    assertEquals(1, detections.size());
    Detection saved = detections.getFirst();
    assertEquals(uuid, saved.uuid());
    assertEquals("VpnPlayer", saved.username());
    assertEquals("VPN", saved.reason());
    assertEquals(DetectionType.PROXY, saved.type());
    assertTrue(
        saved.timestamp() >= before && saved.timestamp() <= after,
        "Expected detection timestamp within check window");
  }

  @Test
  void checkPlayerSavesCountryDetectionToDatabase() throws Exception {
    UUID uuid = UUID.randomUUID();
    String ip = "203.0.113.20";
    when(vpnConfig.getCountryList()).thenReturn(List.of("US"));
    when(vpnConfig.getWhitelistCountries()).thenReturn(true);

    vpnExecutor.nextResponse =
        VPNResponse.builder()
            .ip(ip)
            .method("N/A")
            .countryName("France")
            .countryCode("FR")
            .city("Paris")
            .proxy(false)
            .success(true)
            .build();

    RecordingPlayer player = new RecordingPlayer(uuid, "CountryPlayer", InetAddress.getByName(ip));
    player.checkPlayer();

    awaitCondition(() -> !database.getDetections(uuid).isEmpty());

    List<Detection> detections = database.getDetections(uuid);
    assertEquals(1, detections.size());
    Detection saved = detections.getFirst();
    assertEquals(uuid, saved.uuid());
    assertEquals("CountryPlayer", saved.username());
    assertEquals("France (FR)", saved.reason());
    assertEquals(DetectionType.COUNTRY, saved.type());
  }

  @Test
  void checkPlayerSavesDetectionOnCachedHit() throws Exception {
    UUID uuid = UUID.randomUUID();
    String ip = "203.0.113.30";
    VPNResponse cachedResp =
        VPNResponse.builder()
            .ip(ip)
            .method("Tor")
            .countryName("Sweden")
            .countryCode("SE")
            .city("Stockholm")
            .proxy(true)
            .success(true)
            .build();

    APIPlayer.checkResultCache.put(ip, new CheckResult(cachedResp, ResultType.DENIED_PROXY, true));

    RecordingPlayer player = new RecordingPlayer(uuid, "CachedVpnUser", InetAddress.getByName(ip));
    CheckResult result = player.checkPlayer();
    assertEquals(ResultType.DENIED_PROXY, result.resultType());

    awaitCondition(() -> !database.getDetections(uuid).isEmpty());

    List<Detection> detections = database.getDetections(uuid);
    assertEquals(1, detections.size());
    assertEquals("Tor", detections.getFirst().reason());
    assertEquals(DetectionType.PROXY, detections.getFirst().type());
  }

  @Test
  void checkPlayerSavesDetectionInAlertOnlyModeWithoutKicking() throws Exception {
    UUID uuid = UUID.randomUUID();
    String ip = "203.0.113.40";
    when(vpnConfig.isKickPlayers()).thenReturn(false);
    when(vpnConfig.isCommandsEnabled()).thenReturn(false);
    when(vpnConfig.isAlertToSTaff()).thenReturn(true);

    RecordingPlayer staff =
        new RecordingPlayer(UUID.randomUUID(), "StaffMember", InetAddress.getByName("127.0.0.1"));
    staff.setAlertsEnabled(true);
    when(playerExecutor.getOnlinePlayers()).thenReturn(List.of(staff));

    vpnExecutor.nextResponse =
        VPNResponse.builder()
            .ip(ip)
            .method("Datacenter")
            .countryName("United Kingdom")
            .countryCode("GB")
            .city("London")
            .proxy(true)
            .success(true)
            .build();

    RecordingPlayer player = new RecordingPlayer(uuid, "AlertOnlyUser", InetAddress.getByName(ip));
    player.checkPlayer();

    awaitCondition(() -> !database.getDetections(uuid).isEmpty());

    assertEquals(0, player.kicks.get(), "Player should not be kicked when kickPlayers=false");
    assertEquals(1, staff.messages.get(), "Staff should be alerted");
    List<Detection> detections = database.getDetections(uuid);
    assertEquals(1, detections.size());
    assertEquals("Datacenter", detections.getFirst().reason());
    assertEquals(DetectionType.PROXY, detections.getFirst().type());
  }

  @Test
  void checkPlayerDoesNotSaveAllowedOrWhitelistedPlayers() throws Exception {
    UUID allowedUuid = UUID.randomUUID();
    String ip = "203.0.113.50";
    vpnExecutor.nextResponse =
        VPNResponse.builder()
            .ip(ip)
            .method("N/A")
            .countryName("United States")
            .countryCode("US")
            .city("Chicago")
            .proxy(false)
            .success(true)
            .build();

    RecordingPlayer allowed =
        new RecordingPlayer(allowedUuid, "CleanPlayer", InetAddress.getByName(ip));
    allowed.checkPlayer();

    UUID whitelistedUuid = UUID.randomUUID();
    database.addWhitelist(whitelistedUuid);
    RecordingPlayer whitelisted =
        new RecordingPlayer(whitelistedUuid, "VipPlayer", InetAddress.getByName("203.0.113.51"));
    assertEquals(ResultType.WHITELISTED, whitelisted.checkPlayer().resultType());

    // Wait briefly for any async tasks to settle
    Thread.sleep(200);
    assertTrue(database.getRecentDetections(10).isEmpty());
  }

  @Test
  void kickRetryDoesNotRecordDuplicateDetection() throws Exception {
    UUID uuid = UUID.randomUUID();
    String ip = "203.0.113.60";
    VPNResponse response =
        VPNResponse.builder()
            .ip(ip)
            .method("Proxy")
            .countryName("Canada")
            .countryCode("CA")
            .city("Toronto")
            .proxy(true)
            .success(true)
            .build();
    CheckResult checkResult = new CheckResult(response, ResultType.DENIED_PROXY, false);
    RecordingPlayer player = new RecordingPlayer(uuid, "RetryUser", InetAddress.getByName(ip));

    vpnExecutor.handleKickingOfPlayer(checkResult, player);
    awaitCondition(() -> database.getDetections(uuid).size() == 1);

    // Simulate the internal kick-check retry calling the private overload with recordDetection=false
    Method retryMethod =
        VPNExecutor.class.getDeclaredMethod(
            "handleKickingOfPlayer", CheckResult.class, APIPlayer.class, boolean.class);
    retryMethod.setAccessible(true);
    retryMethod.invoke(vpnExecutor, checkResult, player, false);

    Thread.sleep(200);
    assertEquals(
        1, database.getDetections(uuid).size(), "Kick retries must not save duplicate detections");
  }

  private static void awaitCondition(java.util.function.BooleanSupplier condition)
      throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline) {
      if (condition.getAsBoolean()) {
        return;
      }
      LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(25));
      if (Thread.interrupted()) {
        throw new InterruptedException("Interrupted while waiting for condition");
      }
    }
    fail("Timed out waiting for expected condition");
  }

  private static void setAntiVpnInstance(AntiVPN instance) throws Exception {
    Field instanceField = AntiVPN.class.getDeclaredField("INSTANCE");
    instanceField.setAccessible(true);
    instanceField.set(null, instance);
  }

  private static final class StubVPNExecutor extends VPNExecutor {
    private volatile VPNResponse nextResponse = VPNResponse.FAILED_RESPONSE;

    @Override
    public CompletableFuture<VPNResponse> checkIp(String ip) {
      return CompletableFuture.completedFuture(nextResponse);
    }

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
  }

  private static final class RecordingPlayer extends APIPlayer {
    private final AtomicInteger messages = new AtomicInteger();
    private final AtomicInteger kicks = new AtomicInteger();

    RecordingPlayer(UUID uuid, String name, InetAddress ip) {
      super(uuid, name, ip);
    }

    @Override
    public void sendMessage(String message) {
      messages.incrementAndGet();
    }

    @Override
    public void kickPlayer(String reason) {
      kicks.incrementAndGet();
    }

    @Override
    public boolean hasPermission(String permission) {
      return false;
    }
  }
}
