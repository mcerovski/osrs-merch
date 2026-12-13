package com.osrsmerch.data;

import com.google.gson.Gson;
import com.osrsmerch.data.model.HourlyVolumes;
import com.osrsmerch.data.model.ItemMeta;
import com.osrsmerch.data.model.PricePoint;
import com.osrsmerch.data.model.Timeseries;
import com.osrsmerch.data.model.VolumeWindow;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class WikiPriceClientTest
{
	private static final String USER_AGENT = "osrs-merch RuneLite plugin (github.com/mcerovski/osrs-merch)";
	private static final Instant NOW = Instant.ofEpochSecond(1797165000L);

	private MockWebServer server;
	private WikiPriceClient client;

	@Before
	public void setUp() throws IOException
	{
		server = new MockWebServer();
		server.start();
		client = clientWith(new OkHttpClient());
	}

	@After
	public void tearDown() throws IOException
	{
		server.shutdown();
	}

	private WikiPriceClient clientWith(OkHttpClient http)
	{
		return new WikiPriceClient(http, new Gson(), server.url("/"));
	}

	private static Reader fixture(String name)
	{
		return new InputStreamReader(
			WikiPriceClientTest.class.getResourceAsStream("/fixtures/" + name), StandardCharsets.UTF_8);
	}

	private static String fixtureText(String name) throws IOException
	{
		try (Reader r = fixture(name))
		{
			StringBuilder sb = new StringBuilder();
			char[] buf = new char[8192];
			int n;
			while ((n = r.read(buf)) >= 0)
			{
				sb.append(buf, 0, n);
			}
			return sb.toString();
		}
	}

	private WikiPriceClient parser()
	{
		return client;
	}

	// ---- parsing ----

	@Test
	public void parseMapping_recordedFile() throws IOException
	{
		List<ItemMeta> items;
		try (Reader r = fixture("mapping.json"))
		{
			items = parser().parseMapping(r);
		}
		assertEquals(4682, items.size());
		long noLimit = items.stream().filter(i -> i.getBuyLimit() == null).count();
		assertEquals(516, noLimit);
		ItemMeta first = items.get(0);
		assertEquals(10344, first.getId());
		assertEquals("3rd Age amulet", first.getName());
		assertEquals(Integer.valueOf(8), first.getBuyLimit());
		assertTrue(first.isMembers());
	}

	@Test
	public void parseMapping_membersFalseWhenAbsent_limitNullWhenAbsent() throws IOException
	{
		List<ItemMeta> items = parser().parseMapping(new StringReader("[{\"id\":2,\"name\":\"Cannonball\"}]"));
		assertEquals(1, items.size());
		assertFalse(items.get(0).isMembers());
		assertNull(items.get(0).getBuyLimit());
		assertEquals("Cannonball", items.get(0).getName());
	}

	@Test
	public void parseLatest_keyedByIntId() throws IOException
	{
		Map<Integer, PricePoint> latest;
		try (Reader r = fixture("latest.json"))
		{
			latest = parser().parseLatest(r);
		}
		assertEquals(4559, latest.size());
		assertNotNull(latest.get(2));
	}

	@Test
	public void parseLatest_nullSidesStayNull() throws IOException
	{
		Map<Integer, PricePoint> latest;
		try (Reader r = fixture("latest-nulls.json"))
		{
			latest = parser().parseLatest(r);
		}
		assertEquals(4, latest.size());

		PricePoint full = latest.get(2);
		assertEquals(Long.valueOf(217), full.getHigh());
		assertEquals(Long.valueOf(1797164900L), full.getHighTime());
		assertEquals(Long.valueOf(215), full.getLow());
		assertEquals(Long.valueOf(1797164890L), full.getLowTime());

		PricePoint noHigh = latest.get(4151);
		assertNull(noHigh.getHigh());
		assertNull(noHigh.getHighTime());
		assertEquals(Long.valueOf(1500000), noHigh.getLow());

		PricePoint noLow = latest.get(4153);
		assertEquals(Long.valueOf(2000000), noLow.getHigh());
		assertNull(noLow.getLow());
		assertNull(noLow.getLowTime());

		PricePoint none = latest.get(4587);
		assertNull(none.getHigh());
		assertNull(none.getHighTime());
		assertNull(none.getLow());
		assertNull(none.getLowTime());
	}

	@Test
	public void parseHourly_recordedFile() throws IOException
	{
		HourlyVolumes hv;
		try (Reader r = fixture("1h.json"))
		{
			hv = parser().parseHourly(r);
		}
		assertEquals(1797156000L, hv.getBucketStart());
		assertEquals(3067, hv.getWindows().size());

		VolumeWindow cannon = hv.getWindows().get(2);
		assertEquals(Double.valueOf(217), cannon.getAvgHighPrice());
		assertEquals(551367L, cannon.getHighVolume());
		assertEquals(Double.valueOf(211), cannon.getAvgLowPrice());
		assertEquals(751111L, cannon.getLowVolume());

		VolumeWindow noHigh = hv.getWindows().get(50);
		assertNull(noHigh.getAvgHighPrice());
		assertEquals(0L, noHigh.getHighVolume());
		assertEquals(Double.valueOf(5), noHigh.getAvgLowPrice());
		assertEquals(1799L, noHigh.getLowVolume());
	}

	@Test
	public void parseHourly_missingVolumeIsZero() throws IOException
	{
		String json = "{\"data\":{\"7\":{\"avgHighPrice\":10.5,\"avgLowPrice\":null}},\"timestamp\":3600}";
		HourlyVolumes hv = parser().parseHourly(new StringReader(json));
		assertEquals(3600L, hv.getBucketStart());
		VolumeWindow w = hv.getWindows().get(7);
		assertEquals(Double.valueOf(10.5), w.getAvgHighPrice());
		assertEquals(0L, w.getHighVolume());
		assertNull(w.getAvgLowPrice());
		assertEquals(0L, w.getLowVolume());
	}

	@Test
	public void parseTimeseries_5mTrimmedToLast24h() throws IOException
	{
		Timeseries ts;
		try (Reader r = fixture("timeseries-2-5m.json"))
		{
			ts = parser().parseTimeseries(r, 2, "5m", NOW);
		}
		assertEquals(2, ts.getItemId());
		assertEquals("5m", ts.getTimestep());
		assertEquals(NOW, ts.getFetchedAt());

		List<Timeseries.TimeseriesPoint> pts = ts.getPoints();
		long last = pts.get(pts.size() - 1).getTimestamp();
		assertEquals(1797164400L, last);
		assertEquals(289, pts.size());
		assertTrue(pts.get(0).getTimestamp() >= last - 86400L);
		assertEquals(last - 86400L, pts.get(0).getTimestamp());
		for (int i = 1; i < pts.size(); i++)
		{
			assertTrue(pts.get(i).getTimestamp() > pts.get(i - 1).getTimestamp());
		}
	}

	@Test
	public void parseTimeseries_24hKeepsAllPoints() throws IOException
	{
		Timeseries ts;
		try (Reader r = fixture("timeseries-2-24h.json"))
		{
			ts = parser().parseTimeseries(r, 2, "24h", NOW);
		}
		assertEquals("24h", ts.getTimestep());
		assertEquals(365, ts.getPoints().size());
		assertEquals(1765497600L, ts.getPoints().get(0).getTimestamp());
	}

	// ---- requests ----

	private RecordedRequest takeRequest() throws InterruptedException
	{
		RecordedRequest req = server.takeRequest(2, TimeUnit.SECONDS);
		assertNotNull("no request received", req);
		return req;
	}

	private void assertPlainRequest(RecordedRequest req)
	{
		assertEquals("GET", req.getMethod());
		assertEquals(USER_AGENT, req.getHeader("User-Agent"));
		assertNull(req.getHeader("Cookie"));
		assertNull(req.getHeader("Authorization"));
	}

	@Test
	public void mapping_requestShape() throws Exception
	{
		server.enqueue(new MockResponse().setBody(fixtureText("mapping.json")));
		assertEquals(4682, client.mapping().size());
		RecordedRequest req = takeRequest();
		assertPlainRequest(req);
		assertEquals("/mapping", req.getPath());
	}

	@Test
	public void latest_requestShape() throws Exception
	{
		server.enqueue(new MockResponse().setBody(fixtureText("latest-nulls.json")));
		assertEquals(4, client.latest().size());
		RecordedRequest req = takeRequest();
		assertPlainRequest(req);
		assertEquals("/latest", req.getPath());
	}

	@Test
	public void hourly_bareRequestHasNoQuery() throws Exception
	{
		server.enqueue(new MockResponse().setBody(fixtureText("1h.json")));
		assertEquals(1797156000L, client.hourly(null).getBucketStart());
		RecordedRequest req = takeRequest();
		assertPlainRequest(req);
		assertEquals("/1h", req.getPath());
	}

	@Test
	public void hourly_withTimestampQuery() throws Exception
	{
		server.enqueue(new MockResponse().setBody(fixtureText("1h-prev1.json")));
		client.hourly(1797152400L);
		RecordedRequest req = takeRequest();
		assertPlainRequest(req);
		assertEquals("/1h?timestamp=1797152400", req.getPath());
	}

	@Test
	public void timeseries_requestShape() throws Exception
	{
		server.enqueue(new MockResponse().setBody(fixtureText("timeseries-2-5m.json")));
		server.enqueue(new MockResponse().setBody(fixtureText("timeseries-2-24h.json")));

		Timeseries fiveMin = client.timeseries(2, "5m", NOW);
		assertEquals(289, fiveMin.getPoints().size());
		RecordedRequest first = takeRequest();
		assertPlainRequest(first);
		assertEquals("/timeseries?id=2&timestep=5m", first.getPath());

		Timeseries daily = client.timeseries(2, "24h", NOW);
		assertEquals(365, daily.getPoints().size());
		RecordedRequest second = takeRequest();
		assertPlainRequest(second);
		assertEquals("/timeseries?id=2&timestep=24h", second.getPath());
	}

	// ---- failures ----

	@Test
	public void status403_throwsPriceApiException() throws Exception
	{
		server.enqueue(new MockResponse().setResponseCode(403).setBody("forbidden"));
		try
		{
			client.latest();
			fail("expected PriceApiException");
		}
		catch (PriceApiException e)
		{
			assertEquals(403, e.getStatus());
		}
	}

	@Test
	public void status500_throwsPriceApiException() throws Exception
	{
		server.enqueue(new MockResponse().setResponseCode(500));
		try
		{
			client.mapping();
			fail("expected PriceApiException");
		}
		catch (PriceApiException e)
		{
			assertEquals(500, e.getStatus());
		}
	}

	@Test
	public void malformedJson_throwsIoException() throws Exception
	{
		server.enqueue(new MockResponse().setBody("{\"data\": [oops"));
		try
		{
			client.latest();
			fail("expected IOException");
		}
		catch (PriceApiException e)
		{
			fail("malformed JSON must not look like an HTTP failure");
		}
		catch (IOException expected)
		{
			// ok
		}
	}

	@Test
	public void noResponse_throwsIoExceptionNotPriceApiException() throws Exception
	{
		server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
		OkHttpClient fast = new OkHttpClient().newBuilder().readTimeout(200, TimeUnit.MILLISECONDS).build();
		WikiPriceClient slow = clientWith(fast);
		try
		{
			slow.latest();
			fail("expected IOException");
		}
		catch (PriceApiException e)
		{
			fail("timeout has no HTTP status");
		}
		catch (IOException expected)
		{
			// ok
		}
	}

	// ---- http client ----

	@Test
	public void httpClient_appliesTimeoutsAndSharesPoolAndDispatcher()
	{
		OkHttpClient injected = new OkHttpClient();
		OkHttpClient derived = WikiPriceClient.httpClient(injected);
		assertEquals(3000, derived.connectTimeoutMillis());
		assertEquals(5000, derived.readTimeoutMillis());
		assertEquals(5000, derived.callTimeoutMillis());
		assertSame(injected.connectionPool(), derived.connectionPool());
		assertSame(injected.dispatcher(), derived.dispatcher());
	}
}
