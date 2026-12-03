package dev.brighten.antivpn.database;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import dev.brighten.antivpn.AntiVPN;
import dev.brighten.antivpn.api.Detection;
import dev.brighten.antivpn.api.DetectionType;
import dev.brighten.antivpn.api.VPNConfig;
import dev.brighten.antivpn.api.VPNExecutor;
import dev.brighten.antivpn.database.sql.utils.MySQL;
import dev.brighten.antivpn.utils.CIDRUtils;
import dev.brighten.antivpn.web.objects.VPNResponse;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

abstract class DatabaseIntegrationTestSupport {

  @TempDir Path pluginFolder;

  @Mock protected AntiVPN antiVPN;

  @Mock protected VPNConfig vpnConfig;

  protected TestVPNExecutor vpnExecutor;
  private AutoCloseable mocks;
  private final AtomicReference<VPNDatabase> activeDatabase = new AtomicReference<>();

  @BeforeEach
  void setUpBase() throws Exception {
    mocks = MockitoAnnotations.openMocks(this);
    vpnExecutor = new TestVPNExecutor();

    when(antiVPN.getVpnConfig()).thenReturn(vpnConfig);
    when(antiVPN.getExecutor()).thenReturn(vpnExecutor);
    when(antiVPN.getPluginFolder()).thenReturn(pluginFolder.toFile());
    when(antiVPN.getDatabase()).thenAnswer(invocation -> activeDatabase.get());

    lenient().when(vpnConfig.isDatabaseEnabled()).thenReturn(true);
    lenient().when(vpnConfig.cachedResults()).thenReturn(true);
    lenient().when(vpnConfig.getUsername()).thenReturn("testuser");
    lenient().when(vpnConfig.getPassword()).thenReturn("testpass");
    lenient().when(vpnConfig.getDatabaseName()).thenReturn("antivpn");
    lenient().when(vpnConfig.getIp()).thenReturn("127.0.0.1");
    lenient().when(vpnConfig.getPort()).thenReturn(-1);
    lenient().when(vpnConfig.mongoDatabaseURL()).thenReturn("");
    lenient().when(vpnConfig.useDatabaseCreds()).thenReturn(false);

    setAntiVpnInstance(antiVPN);
  }

  @AfterEach
  void tearDownBase() throws Exception {
    VPNDatabase database = activeDatabase.getAndSet(null);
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

    if (mocks != null) {
      mocks.close();
    }
  }

  protected void registerDatabase(VPNDatabase database) {
    activeDatabase.set(database);
  }

  protected void assertDatabaseContract(VPNDatabase database) throws Exception {
    registerDatabase(database);
    database.init();

    VPNResponse response =
        VPNResponse.builder()
            .ip("1.2.3.4")
            .asn("AS123")
            .countryName("United States")
            .countryCode("US")
            .city("New York")
            .proxy(true)
            .cached(true)
            .success(true)
            .build();

    database.cacheResponse(response);

    Optional<VPNResponse> storedResponse = awaitStoredResponse(database, response.getIp());
    assertTrue(storedResponse.isPresent(), "Expected cached response to be stored");
    assertEquals("AS123", storedResponse.get().getAsn());
    assertTrue(storedResponse.get().isProxy());

    database.deleteResponse(response.getIp());
    awaitCondition(
        () -> database.getStoredResponse(response.getIp()).isEmpty(),
        "Expected cached response to be deleted");

    database.cacheResponse(response);
    awaitCondition(
        () -> database.getStoredResponse(response.getIp()).isPresent(),
        "Expected cached response to be restored");

    UUID uuid = UUID.randomUUID();
    assertFalse(database.isWhitelisted(uuid));
    database.addWhitelist(uuid);
    awaitCondition(() -> database.isWhitelisted(uuid), "Expected UUID whitelist entry to exist");
    List<UUID> whitelisted = database.getAllWhitelisted();
    assertTrue(whitelisted.contains(uuid));
    database.removeWhitelist(uuid);
    awaitCondition(
        () -> !database.isWhitelisted(uuid), "Expected UUID whitelist entry to be removed");

    CIDRUtils cidr = new CIDRUtils("192.168.1.0/24");
    assertFalse(database.isWhitelisted(cidr));
    database.addWhitelist(cidr);
    awaitCondition(() -> database.isWhitelisted(cidr), "Expected CIDR whitelist entry to exist");
    List<CIDRUtils> whitelistedIps = database.getAllWhitelistedIps();
    assertTrue(whitelistedIps.stream().anyMatch(entry -> entry.getCidr().equals(cidr.getCidr())));
    database.removeWhitelist(cidr);
    awaitCondition(
        () -> !database.isWhitelisted(cidr), "Expected CIDR whitelist entry to be removed");

    database.updateAlertsState(uuid, true);
    awaitCondition(() -> awaitAlertsState(database, uuid), "Expected alerts to be enabled");
    database.updateAlertsState(uuid, false);
    awaitCondition(() -> !awaitAlertsState(database, uuid), "Expected alerts to be disabled");

    database.clearResponses();
    awaitCondition(
        () -> database.getStoredResponse(response.getIp()).isEmpty(),
        "Expected cached responses to be cleared");

    UUID detectedUuid = UUID.randomUUID();
    long firstTs = System.currentTimeMillis() - 5_000L;
    long secondTs = firstTs + 2_000L;
    long thirdTs = firstTs + 4_000L;

    Detection proxyDetection =
        new Detection(firstTs, detectedUuid, "ProxyUser", "Hosting", DetectionType.PROXY);
    Detection countryDetection =
        new Detection(
            secondTs, detectedUuid, "ProxyUser", "Russia (RU)", DetectionType.COUNTRY);
    Detection offlineDetection =
        new Detection(thirdTs, null, "OfflineUser", "VPN", DetectionType.PROXY);

    database.saveDetection(proxyDetection);
    database.saveDetection(countryDetection);
    database.saveDetection(offlineDetection);

    List<Detection> byUuid = database.getDetections(detectedUuid);
    assertEquals(2, byUuid.size(), "Expected two detections stored for player UUID");
    assertEquals(countryDetection, byUuid.get(0), "Expected newest detection first");
    assertEquals(proxyDetection, byUuid.get(1));

    List<Detection> byUsername = database.getDetections("proxyuser");
    assertEquals(2, byUsername.size(), "Expected case-insensitive username lookup");
    assertEquals(countryDetection, byUsername.get(0));
    assertEquals(proxyDetection, byUsername.get(1));

    List<Detection> proxyDetections = database.getDetections(DetectionType.PROXY);
    assertEquals(2, proxyDetections.size(), "Expected two PROXY detections");
    assertEquals(offlineDetection, proxyDetections.get(0));
    assertEquals(proxyDetection, proxyDetections.get(1));

    List<Detection> countryDetections = database.getDetections(DetectionType.COUNTRY);
    assertEquals(1, countryDetections.size(), "Expected one COUNTRY detection");
    assertEquals(countryDetection, countryDetections.getFirst());

    List<Detection> recent = database.getRecentDetections(2);
    assertEquals(2, recent.size(), "Expected limit to cap returned recent detections");
    assertEquals(offlineDetection, recent.get(0));
    assertEquals(countryDetection, recent.get(1));
  }

  private Optional<VPNResponse> awaitStoredResponse(VPNDatabase database, String ip)
      throws InterruptedException {
    AtomicReference<Optional<VPNResponse>> result = new AtomicReference<>(Optional.empty());
    awaitCondition(
        () -> {
          Optional<VPNResponse> response = database.getStoredResponse(ip);
          result.set(response);
          return response.isPresent();
        },
        "Timed out waiting for cached response");
    return result.get();
  }

  private boolean awaitAlertsState(VPNDatabase database, UUID uuid) throws InterruptedException {
    CountDownLatch latch = new CountDownLatch(1);
    AtomicReference<Boolean> result = new AtomicReference<>(false);
    database.alertsState(
        uuid,
        enabled -> {
          result.set(enabled);
          latch.countDown();
        });
    assertTrue(latch.await(2, TimeUnit.SECONDS), "Timed out waiting for alerts state callback");
    return result.get();
  }

  protected void awaitCondition(CheckedBooleanSupplier condition, String failureMessage)
      throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline) {
      try {
        if (condition.getAsBoolean()) {
          return;
        }
      } catch (Exception e) {
        fail(e.getMessage(), e);
        return;
      }
      LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(100));
      if (Thread.interrupted()) {
        throw new InterruptedException("Interrupted while waiting for condition");
      }
    }
    fail(failureMessage);
  }

  private static void setAntiVpnInstance(AntiVPN instance) throws Exception {
    Field instanceField = AntiVPN.class.getDeclaredField("INSTANCE");
    instanceField.setAccessible(true);
    instanceField.set(null, instance);
  }

  @FunctionalInterface
  protected interface CheckedBooleanSupplier {
    boolean getAsBoolean() throws Exception;
  }

  protected static final class TestVPNExecutor extends VPNExecutor {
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
}
