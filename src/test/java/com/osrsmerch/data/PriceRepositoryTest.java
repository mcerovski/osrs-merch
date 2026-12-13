package com.osrsmerch.data;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.osrsmerch.Fixtures;
import com.osrsmerch.data.model.MarketSnapshot;
import com.osrsmerch.data.model.PricePoint;
import com.osrsmerch.data.model.Timeseries;
import com.osrsmerch.engine.Opportunity;
import com.osrsmerch.engine.OpportunityEngine;
import com.osrsmerch.engine.RankingSettings;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Scheduling, backoff, request budget, disk cache and timeseries cache of {@link PriceRepository}. */
public class PriceRepositoryTest
{
	private static final long B = Fixtures.HOUR_BUCKET;
	private static final long HOUR = 3600L;

	private static final String MAPPING = "/mapping";
	private static final String LATEST = "/latest";

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private MockWebServer server;
	private MutableClock clock;
	private PriceRepository repo;

	private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();
	private final Map<String, Integer> failCodes = new ConcurrentHashMap<>();
	private volatile boolean failAll;
	private final Set<String> hangs = ConcurrentHashMap.newKeySet();
	private final Map<String, String> bodies = new ConcurrentHashMap<>();

	@Before
	public void setUp() throws IOException
	{
		server = new MockWebServer();
		server.setDispatcher(new Dispatcher()
		{
			@Override
			public MockResponse dispatch(RecordedRequest request)
			{
				requests.add(request);
				String path = request.getPath();
				if (hangs.contains(path))
				{
					return new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE);
				}
				if (failAll)
				{
					return new MockResponse().setResponseCode(503);
				}
				Integer code = failCodes.get(path);
				if (code != null)
				{
					return new MockResponse().setResponseCode(code);
				}
				String body = bodies.containsKey(path) ? bodies.get(path) : bodyFor(path);
				if (body == null)
				{
					return new MockResponse().setResponseCode(404);
				}
				return new MockResponse().setResponseCode(200).setBody(body);
			}
		});
		server.start();
		clock = new MutableClock(Fixtures.nowForBucket());
		repo = newRepo(new OkHttpClient());
	}

	@After
	public void tearDown() throws IOException
	{
		server.shutdown();
	}

	private PriceRepository newRepo(OkHttpClient http)
	{
		WikiPriceClient client = new WikiPriceClient(http, new Gson(), server.url("/"));
		return new PriceRepository(client, new Gson(), tmp.getRoot(), clock);
	}

	// ---- cold start and backfill ----

	@Test
	public void coldPollRequestsMappingLatestAndCurrentHourThenPublishesOneHour()
	{
		assertTrue(repo.poll());

		assertEquals(List.of(MAPPING, LATEST, hourPath(B)), paths(0));
		MarketSnapshot s = repo.snapshot();
		assertEquals(1, s.getHours().size());
		assertEquals(B, s.getHours().get(0).getBucketStart());
		assertFalse(s.isFromCache());
		assertFalse(s.isOffline());
		assertNull(s.getLastError());
		assertFalse(s.getItems().isEmpty());
		assertFalse(s.getLatest().isEmpty());
	}

	@Test
	public void secondPollBackfillsThreeBucketsAndThirdPollIsIdle()
	{
		assertTrue(repo.poll());
		int mark = requests.size();

		assertTrue(repo.poll());
		List<String> backfill = paths(mark);
		assertEquals(3, backfill.size());
		assertTrue(backfill.containsAll(List.of(hourPath(B - HOUR), hourPath(B - 2 * HOUR), hourPath(B - 3 * HOUR))));
		assertEquals(4, repo.snapshot().getHours().size());

		mark = requests.size();
		assertFalse(repo.poll());
		assertEquals(0, requests.size() - mark);
	}

	@Test
	public void pollWithNothingDueMakesNoRequest()
	{
		warmUp();
		int mark = requests.size();

		clock.advance(Duration.ofSeconds(10));

		assertFalse(repo.poll());
		assertEquals(0, requests.size() - mark);
	}

	@Test
	public void emptyHourBucketFallsBackOneHourAndBackfillsBeforeTheUsedBucket()
	{
		bodies.put(hourPath(B), "{\"data\":{},\"timestamp\":" + B + "}");

		assertTrue(repo.poll());
		assertEquals(List.of(MAPPING, LATEST, hourPath(B), hourPath(B - HOUR)), paths(0));
		MarketSnapshot s = repo.snapshot();
		assertEquals(1, s.getHours().size());
		assertEquals(B - HOUR, s.getHours().get(0).getBucketStart());
		assertFalse(s.getHours().get(0).getWindows().isEmpty());

		int mark = requests.size();
		assertTrue(repo.poll());
		List<String> backfill = paths(mark);
		assertEquals(3, backfill.size());
		assertTrue(backfill.containsAll(List.of(hourPath(B - 2 * HOUR), hourPath(B - 3 * HOUR), hourPath(B - 4 * HOUR))));
		s = repo.snapshot();
		assertEquals(4, s.getHours().size());
		assertEquals(B - HOUR, s.getHours().get(0).getBucketStart());
		assertEquals(B - 4 * HOUR, s.getHours().get(3).getBucketStart());

		mark = requests.size();
		assertFalse(repo.poll());
		assertEquals(0, requests.size() - mark);
	}

	// ---- network failure aborts the tick ----

	@Test
	public void networkFailureAbortsTheTickAndSkippedEndpointsStayDue()
	{
		repo = newRepo(new OkHttpClient.Builder()
			.readTimeout(200, TimeUnit.MILLISECONDS)
			.retryOnConnectionFailure(false)
			.build());
		hangs.add(LATEST);

		repo.poll();

		assertEquals(List.of(MAPPING, LATEST), paths(0));
		assertNotNull(repo.snapshot().getLastError());
		assertTrue(repo.snapshot().isOffline());

		// Same clock time: /latest is backing off, /mapping is done, /1h was skipped and is due.
		int mark = requests.size();
		hangs.clear();
		repo.poll();
		List<String> second = paths(mark);
		assertEquals(hourPath(B), second.get(0));
		assertFalse(second.contains(LATEST));
		assertFalse(second.contains(MAPPING));

		// /latest backs off exactly 1 minute.
		mark = requests.size();
		clock.advance(Duration.ofSeconds(59));
		repo.poll();
		assertFalse(paths(mark).contains(LATEST));
		clock.advance(Duration.ofSeconds(1));
		repo.poll();
		assertTrue(paths(mark).contains(LATEST));
		assertFalse(repo.snapshot().isOffline());
		assertNull(repo.snapshot().getLastError());
	}

	@Test
	public void serverErrorOnLatestDoesNotAbortTheTick()
	{
		failCodes.put(LATEST, 500);

		repo.poll();

		assertEquals(List.of(MAPPING, LATEST, hourPath(B)), paths(0));
		assertNotNull(repo.snapshot().getLastError());
		assertTrue(repo.snapshot().isOffline());
	}

	// ---- intervals ----

	@Test
	public void latestIsDueEverySixtySecondsAndHourlyEveryFiveMinutes()
	{
		warmUp();
		int mark = requests.size();

		clock.advance(Duration.ofSeconds(59));
		repo.poll();
		assertEquals(0, requests.size() - mark);

		clock.advance(Duration.ofSeconds(1));
		repo.poll();
		assertEquals(List.of(LATEST), paths(mark));

		// Jump to 299 s: /latest is due again, /1h is not yet.
		mark = requests.size();
		clock.advance(Duration.ofSeconds(239));
		repo.poll();
		assertEquals(List.of(LATEST), paths(mark));

		// 300 s: /1h is due, /latest is not.
		mark = requests.size();
		clock.advance(Duration.ofSeconds(1));
		repo.poll();
		assertEquals(List.of(hourPath(B)), paths(mark));
	}

	@Test
	public void mappingIsDueEveryTwentyFourHours()
	{
		warmUp();
		int mark = requests.size();

		clock.advance(Duration.ofSeconds(24 * HOUR - 1));
		drain();
		assertFalse(paths(mark).contains(MAPPING));

		mark = requests.size();
		clock.advance(Duration.ofSeconds(1));
		repo.poll();
		assertEquals(List.of(MAPPING), paths(mark));
	}

	// ---- backoff ----

	@Test
	public void backoffAfterRepeatedServerErrorsIsOneTwoFourEightTenTenMinutesAndResetsOnSuccess()
	{
		warmUp();
		failCodes.put(LATEST, 500);

		int mark = requests.size();
		clock.advance(Duration.ofSeconds(60));
		repo.poll();
		assertEquals(1, count(mark, LATEST));

		for (int minutes : new int[] {1, 2, 4, 8, 10, 10})
		{
			mark = requests.size();
			clock.advance(Duration.ofSeconds(minutes * 60L - 1));
			repo.poll();
			assertEquals("no /latest before " + minutes + " min", 0, count(mark, LATEST));

			mark = requests.size();
			clock.advance(Duration.ofSeconds(1));
			repo.poll();
			assertEquals("/latest after " + minutes + " min", 1, count(mark, LATEST));
		}

		// Still capped at 10 min after the seventh failure; a success resets to the 60 s interval.
		failCodes.remove(LATEST);
		mark = requests.size();
		clock.advance(Duration.ofSeconds(10 * 60L - 1));
		repo.poll();
		assertEquals(0, count(mark, LATEST));
		clock.advance(Duration.ofSeconds(1));
		repo.poll();
		assertEquals(1, count(mark, LATEST));
		assertNull(repo.snapshot().getLastError());

		mark = requests.size();
		clock.advance(Duration.ofSeconds(59));
		repo.poll();
		assertEquals(0, count(mark, LATEST));
		clock.advance(Duration.ofSeconds(1));
		repo.poll();
		assertEquals(1, count(mark, LATEST));
	}

	@Test
	public void forbiddenBacksOffTheSameWay()
	{
		warmUp();
		failCodes.put(LATEST, 403);

		int mark = requests.size();
		clock.advance(Duration.ofSeconds(60));
		repo.poll();
		assertEquals(1, count(mark, LATEST));
		assertNotNull(repo.snapshot().getLastError());

		for (int minutes : new int[] {1, 2, 4})
		{
			mark = requests.size();
			clock.advance(Duration.ofSeconds(minutes * 60L - 1));
			repo.poll();
			assertEquals(0, count(mark, LATEST));
			clock.advance(Duration.ofSeconds(1));
			repo.poll();
			assertEquals(1, count(mark, LATEST));
		}
	}

	@Test
	public void hourlyFailureDoesNotDelayLatest()
	{
		warmUp();
		failCodes.put(hourPath(B), 500);

		clock.advance(Duration.ofSeconds(300));
		repo.poll();
		assertTrue(paths(0).contains(hourPath(B)));
		assertNotNull(repo.snapshot().getLastError());

		int mark = requests.size();
		clock.advance(Duration.ofSeconds(60));
		repo.poll();
		assertEquals(1, count(mark, LATEST));
	}

	@Test
	public void hourlyServerErrorsBackOffOneTwoFourEightTenTenMinutesWhileLatestKeepsItsCadence()
	{
		warmUp();
		failCodes.put(hourPath(B), 500);

		int mark = requests.size();
		clock.advance(Duration.ofSeconds(300));
		repo.poll();
		assertEquals(1, count(mark, hourPath(B)));

		// /latest is unaffected: still every 60 s. The first /1h retry is due after 1 min, not 5.
		mark = requests.size();
		clock.advance(Duration.ofSeconds(59));
		repo.poll();
		assertEquals(0, count(mark, LATEST));
		assertEquals(0, count(mark, hourPath(B)));
		clock.advance(Duration.ofSeconds(1));
		repo.poll();
		assertEquals(1, count(mark, LATEST));
		assertEquals("/1h after 1 min", 1, count(mark, hourPath(B)));

		for (int minutes : new int[] {2, 4, 8, 10, 10})
		{
			mark = requests.size();
			clock.advance(Duration.ofSeconds(minutes * 60L - 1));
			repo.poll();
			assertEquals("no /1h before " + minutes + " min", 0, count(mark, hourPath(B)));

			mark = requests.size();
			clock.advance(Duration.ofSeconds(1));
			repo.poll();
			assertEquals("/1h after " + minutes + " min", 1, count(mark, hourPath(B)));
		}
	}

	@Test
	public void failureKeepsPublishedPricesAndSuccessClearsTheError()
	{
		warmUp();
		MarketSnapshot before = repo.snapshot();
		Map<Integer, PricePoint> prices = new HashMap<>(before.getLatest());
		failCodes.put(LATEST, 500);

		clock.advance(Duration.ofSeconds(60));
		repo.poll();

		MarketSnapshot failed = repo.snapshot();
		assertNotNull(failed.getLastError());
		assertTrue(failed.isOffline());
		assertEquals(prices, failed.getLatest());
		assertEquals(before.getLatestFetchedAt(), failed.getLatestFetchedAt());
		assertEquals(before.getHours(), failed.getHours());

		failCodes.remove(LATEST);
		clock.advance(Duration.ofSeconds(60));
		repo.poll();

		MarketSnapshot ok = repo.snapshot();
		assertNull(ok.getLastError());
		assertFalse(ok.isOffline());
	}

	// ---- manual refresh ----

	@Test
	public void refreshNowForcesLatestAndHourlyOnce()
	{
		warmUp();
		clock.advance(Duration.ofSeconds(10));
		int mark = requests.size();

		repo.refreshNow();
		repo.poll();
		assertEquals(List.of(LATEST, hourPath(B)), paths(mark));

		mark = requests.size();
		repo.poll();
		assertEquals(0, requests.size() - mark);
	}

	@Test
	public void refreshNowDoesNotOverrideBackoff()
	{
		warmUp();
		failCodes.put(LATEST, 500);
		clock.advance(Duration.ofSeconds(60));
		repo.poll();
		failCodes.remove(LATEST);
		clock.advance(Duration.ofSeconds(10));

		int mark = requests.size();
		repo.refreshNow();
		repo.poll();

		List<String> after = paths(mark);
		assertFalse(after.contains(LATEST));
		assertTrue(after.contains(hourPath(B)));
	}

	// ---- budget ----

	@Test
	public void oneHourOfTenSecondPollsStaysWithinTheRequestBudget()
	{
		clock.set(Instant.ofEpochSecond(B + HOUR));
		warmUp();
		int mark = requests.size();

		for (int i = 0; i < 360; i++)
		{
			clock.advance(Duration.ofSeconds(10));
			drain();
		}

		List<String> steady = paths(mark);
		assertTrue("requests in one hour: " + steady.size(), steady.size() <= 72);
		for (String p : steady)
		{
			assertTrue("bulk path only: " + p, p.equals(LATEST) || p.startsWith("/1h?timestamp="));
		}
		assertTrue(count(mark, LATEST) <= 60);
		assertTrue(steady.size() - count(mark, LATEST) <= 12);

		for (RecordedRequest r : requests)
		{
			assertEquals(WikiPriceClient.USER_AGENT, r.getHeader("User-Agent"));
			HttpUrl url = r.getRequestUrl();
			assertTrue("only timestamp query allowed: " + r.getPath(),
				Set.of("timestamp").containsAll(url.queryParameterNames()));
			if (url.encodedPath().equals("/1h"))
			{
				assertNotNull("bare /1h is stale", url.queryParameter("timestamp"));
			}
		}
	}

	// ---- part 2: disk cache ----

	@Test
	public void successfulPollsWriteCacheFilesInContractFormatAndLeaveNoTmp() throws IOException
	{
		long fetchedAt = clock.instant().getEpochSecond();
		warmUp();

		JsonObject mapping = readJson("mapping.json");
		assertEquals(fetchedAt, mapping.get("fetchedAt").getAsLong());
		assertTrue(mapping.get("items").isJsonArray());
		assertFalse(mapping.getAsJsonArray("items").size() == 0);

		JsonObject latest = readJson("latest.json");
		assertEquals(fetchedAt, latest.get("fetchedAt").getAsLong());
		assertTrue(latest.get("data").isJsonObject());
		assertFalse(latest.getAsJsonObject("data").entrySet().isEmpty());

		JsonArray buckets = readJson("hourly.json").getAsJsonArray("buckets");
		assertEquals(4, buckets.size());
		for (JsonElement e : buckets)
		{
			JsonObject b = e.getAsJsonObject();
			assertTrue(b.get("timestamp").getAsLong() > 0);
			assertTrue(b.get("data").isJsonObject());
		}

		String[] names = tmp.getRoot().list();
		assertNotNull(names);
		for (String n : names)
		{
			assertFalse("leftover tmp file: " + n, n.endsWith(".tmp"));
		}
	}

	@Test
	public void loadCachePublishesOfflineSnapshotWithOriginalFetchTime()
	{
		Instant fetchedAt = clock.instant();
		warmUp();
		MarketSnapshot live = repo.snapshot();

		clock.advance(Duration.ofHours(2));
		PriceRepository fresh = newRepo(new OkHttpClient());
		fresh.loadCache();

		MarketSnapshot s = fresh.snapshot();
		assertTrue(s.isFromCache());
		assertTrue(s.isOffline());
		assertEquals(Instant.ofEpochSecond(fetchedAt.getEpochSecond()), s.getLatestFetchedAt());
		assertEquals(live.getItems().size(), s.getItems().size());
		assertEquals(live.getLatest(), s.getLatest());
		assertEquals(4, s.getHours().size());
	}

	@Test
	public void loadCacheWithEmptyDirectoryKeepsEmptySnapshot()
	{
		repo.loadCache();

		assertTrue(repo.snapshot().getItems().isEmpty());
		assertTrue(repo.snapshot().getLatest().isEmpty());
	}

	@Test
	public void mappingIsSkippedWhenCachedCopyIsUnderTwentyFourHoursOld() throws IOException
	{
		warmUp();
		setMappingFetchedAt(clock.instant().getEpochSecond() - (24 * HOUR - 1));

		PriceRepository fresh = newRepo(new OkHttpClient());
		fresh.loadCache();
		int mark = requests.size();
		fresh.poll();

		assertFalse(paths(mark).contains(MAPPING));
		assertTrue(paths(mark).contains(LATEST));
	}

	@Test
	public void mappingIsRequestedWhenCachedCopyIsTwentyFourHoursOld() throws IOException
	{
		warmUp();
		setMappingFetchedAt(clock.instant().getEpochSecond() - 24 * HOUR);

		PriceRepository fresh = newRepo(new OkHttpClient());
		fresh.loadCache();
		int mark = requests.size();
		fresh.poll();

		assertTrue(paths(mark).contains(MAPPING));
	}

	@Test
	public void corruptCacheFileIsRenamedAndTreatedAsMissing() throws IOException
	{
		warmUp();
		File latest = new File(tmp.getRoot(), "latest.json");
		Files.write(latest.toPath(), "{not json".getBytes(StandardCharsets.UTF_8));
		long now = clock.instant().getEpochSecond();

		PriceRepository fresh = newRepo(new OkHttpClient());
		fresh.loadCache();

		assertFalse(latest.exists());
		assertTrue(new File(tmp.getRoot(), "latest.json.corrupt-" + now).exists());
		assertTrue(fresh.snapshot().getLatest().isEmpty());

		int mark = requests.size();
		assertTrue(fresh.poll());
		assertTrue(paths(mark).contains(LATEST));
		assertFalse(fresh.snapshot().getLatest().isEmpty());
	}

	// ---- offline mode (FR-012, FR-050, SC-008) ----

	@Test
	public void offlineStartServesCacheBacksOffKeepsPricesAndRecoversWithoutRefreshNow()
	{
		Instant fetchedAt = Instant.ofEpochSecond(clock.instant().getEpochSecond());
		warmUp();
		clock.advance(Duration.ofMinutes(45));
		failAll = true;

		PriceRepository offline = newRepo(new OkHttpClient());
		offline.loadCache();
		MarketSnapshot cached = offline.snapshot();
		assertTrue(cached.isFromCache());
		assertTrue(cached.isOffline());
		assertEquals(fetchedAt, cached.getLatestFetchedAt());
		Map<Integer, PricePoint> prices = new HashMap<>(cached.getLatest());
		assertFalse(prices.isEmpty());

		// Stale cache: still ranked, every row flagged stale.
		RankingSettings settings = RankingSettings.builder()
			.capital(10_000_000L)
			.capitalSource(RankingSettings.CapitalSource.MANUAL)
			.freeSlots(8)
			.build();
		List<Opportunity> rows = new OpportunityEngine(new Random(1))
			.rank(cached, settings, Map.of(), clock.instant());
		assertFalse(rows.isEmpty());
		for (Opportunity o : rows)
		{
			assertTrue("stale: " + o.getItem().getName(), o.isStale());
		}

		// First poll fails, then /latest backs off 1, 2, 4, 8, 10, 10 minutes.
		int mark = requests.size();
		offline.poll();
		assertEquals(1, count(mark, LATEST));
		assertOfflineWithCachedPrices(offline, fetchedAt, prices);
		for (int minutes : new int[] {1, 2, 4, 8, 10, 10})
		{
			mark = requests.size();
			clock.advance(Duration.ofSeconds(minutes * 60L - 1));
			offline.poll();
			assertEquals("no /latest before " + minutes + " min", 0, count(mark, LATEST));
			assertOfflineWithCachedPrices(offline, fetchedAt, prices);

			mark = requests.size();
			clock.advance(Duration.ofSeconds(1));
			offline.poll();
			assertEquals("/latest after " + minutes + " min", 1, count(mark, LATEST));
			assertOfflineWithCachedPrices(offline, fetchedAt, prices);
		}

		// Server is back: the next due poll publishes live data on its own.
		failAll = false;
		clock.advance(Duration.ofMinutes(10));
		assertTrue(offline.poll());
		MarketSnapshot live = offline.snapshot();
		assertFalse(live.isFromCache());
		assertFalse(live.isOffline());
		assertNull(live.getLastError());
		assertEquals(Instant.ofEpochSecond(clock.instant().getEpochSecond()), live.getLatestFetchedAt());
	}

	@Test
	public void coldStartWithNoCacheAndAllFailuresStaysEmptyWithNoData() throws IOException
	{
		failAll = true;
		PriceRepository cold = new PriceRepository(
			new WikiPriceClient(new OkHttpClient(), new Gson(), server.url("/")),
			new Gson(), tmp.newFolder("cold"), clock);

		cold.loadCache();
		cold.poll();

		MarketSnapshot s = cold.snapshot();
		assertTrue(s.getItems().isEmpty());
		assertTrue(s.getLatest().isEmpty());
		assertEquals(OpportunityEngine.EmptyReason.NO_DATA,
			OpportunityEngine.emptyReason(s, RankingSettings.builder().build()));
	}

	private static void assertOfflineWithCachedPrices(PriceRepository r, Instant fetchedAt,
		Map<Integer, PricePoint> prices)
	{
		MarketSnapshot s = r.snapshot();
		assertTrue(s.isFromCache());
		assertTrue(s.isOffline());
		assertNotNull(s.getLastError());
		assertEquals(fetchedAt, s.getLatestFetchedAt());
		assertEquals(prices, s.getLatest());
	}

	// ---- part 2: timeseries cache ----

	@Test
	public void timeseriesIsCachedForFiveMinutesPerItemAndTimestep() throws IOException
	{
		String path = "/timeseries?id=2&timestep=5m";
		bodies.put(path, fixture("timeseries-2-5m.json"));

		Timeseries first = repo.timeseries(2, "5m");
		assertNotNull(first);
		clock.advance(Duration.ofSeconds(299));
		repo.timeseries(2, "5m");
		assertEquals(1, count(0, path));

		clock.advance(Duration.ofSeconds(1));
		repo.timeseries(2, "5m");
		assertEquals(2, count(0, path));
	}

	@Test
	public void timeseriesCacheIsKeyedByTimestep() throws IOException
	{
		bodies.put("/timeseries?id=2&timestep=5m", fixture("timeseries-2-5m.json"));
		bodies.put("/timeseries?id=2&timestep=24h", fixture("timeseries-2-24h.json"));

		repo.timeseries(2, "5m");
		repo.timeseries(2, "24h");

		assertEquals(1, count(0, "/timeseries?id=2&timestep=5m"));
		assertEquals(1, count(0, "/timeseries?id=2&timestep=24h"));
	}

	@Test
	public void failedTimeseriesThrowsAndIsNotCached() throws IOException
	{
		String path = "/timeseries?id=2&timestep=5m";
		failCodes.put(path, 500);

		try
		{
			repo.timeseries(2, "5m");
			fail("expected IOException");
		}
		catch (IOException expected)
		{
			// expected
		}

		failCodes.remove(path);
		bodies.put(path, fixture("timeseries-2-5m.json"));
		assertNotNull(repo.timeseries(2, "5m"));
		assertEquals(2, count(0, path));
	}

	// ---- helpers ----

	private JsonObject readJson(String name) throws IOException
	{
		File f = new File(tmp.getRoot(), name);
		assertTrue(name + " exists", f.isFile());
		String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
		return new JsonParser().parse(text).getAsJsonObject();
	}

	private void setMappingFetchedAt(long epochSeconds) throws IOException
	{
		JsonObject mapping = readJson("mapping.json");
		mapping.addProperty("fetchedAt", epochSeconds);
		Files.write(new File(tmp.getRoot(), "mapping.json").toPath(),
			mapping.toString().getBytes(StandardCharsets.UTF_8));
	}

	/** Cold poll, backfill poll, then confirm idle. */
	private void warmUp()
	{
		assertTrue(repo.poll());
		assertTrue(repo.poll());
		assertFalse(repo.poll());
	}

	/** Polls until nothing new is published (at most a few calls). */
	private void drain()
	{
		for (int i = 0; i < 5 && repo.poll(); i++)
		{
			// keep polling
		}
	}

	private static String hourPath(long bucket)
	{
		return "/1h?timestamp=" + bucket;
	}

	/** Paths (with query) of the requests recorded since index {@code from}. */
	private List<String> paths(int from)
	{
		List<String> out = new ArrayList<>();
		for (RecordedRequest r : requests.subList(from, requests.size()))
		{
			out.add(r.getPath());
		}
		return out;
	}

	private int count(int from, String path)
	{
		int n = 0;
		for (String p : paths(from))
		{
			if (p.equals(path))
			{
				n++;
			}
		}
		return n;
	}

	private static final Map<String, String> FIXTURE_CACHE = new ConcurrentHashMap<>();

	private static String fixture(String name)
	{
		return FIXTURE_CACHE.computeIfAbsent(name, Fixtures::body);
	}

	/** Default responses: fixtures for known paths, a small generated bucket for any other hour. */
	private static String bodyFor(String path)
	{
		if (path.equals(MAPPING))
		{
			return fixture("mapping.json");
		}
		if (path.equals(LATEST))
		{
			return fixture("latest.json");
		}
		String prefix = "/1h?timestamp=";
		if (path.startsWith(prefix))
		{
			long ts = Long.parseLong(path.substring(prefix.length()));
			if (ts == B)
			{
				return fixture("1h.json");
			}
			for (int k = 1; k <= 3; k++)
			{
				if (ts == B - k * HOUR)
				{
					return fixture("1h-prev" + k + ".json");
				}
			}
			return "{\"data\":{\"2\":{\"avgHighPrice\":217,\"highPriceVolume\":10,"
				+ "\"avgLowPrice\":211,\"lowPriceVolume\":10}},\"timestamp\":" + ts + "}";
		}
		return null;
	}

	private static final class MutableClock extends Clock
	{
		private Instant now;

		MutableClock(Instant start)
		{
			this.now = start;
		}

		void advance(Duration d)
		{
			now = now.plus(d);
		}

		void set(Instant t)
		{
			now = t;
		}

		@Override
		public ZoneId getZone()
		{
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone)
		{
			return this;
		}

		@Override
		public Instant instant()
		{
			return now;
		}
	}
}
